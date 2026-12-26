package com.fintech.core.fraud.internal;

import com.fintech.core.auth.KycTier;
import com.fintech.core.fraud.FraudCheckApi;
import com.fintech.core.fraud.VelocityReservation;
import com.fintech.core.shared.CurrencyCode;
import com.fintech.core.shared.DomainExceptions.BadRequestException;
import com.fintech.core.shared.DomainExceptions.InsufficientFundsException;
import com.fintech.core.shared.DomainExceptions.ServiceUnavailableException;
import com.fintech.core.shared.PiiMasker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
public class RedisVelocityLimiter implements FraudCheckApi {

    private static final Logger log = LoggerFactory.getLogger(RedisVelocityLimiter.class);
    static final long HOURLY_WINDOW_SECONDS = 3600L;
    static final long DAILY_WINDOW_SECONDS = 86400L;
    private static final long TTL_GRACE_SECONDS = 60L;

    private static final DefaultRedisScript<Long> VELOCITY_LUA_SCRIPT = new DefaultRedisScript<>("""
            local countKey = KEYS[1]
            local amountKey = KEYS[2]
            local resKey = KEYS[3]
            local maxCount = tonumber(ARGV[1])
            local txAmount = tonumber(ARGV[2])
            local maxDailyAmount = tonumber(ARGV[3])
            local hourlyTtl = tonumber(ARGV[4])
            local dailyTtl = tonumber(ARGV[5])
            local resValue = ARGV[6]

            local currentCount = tonumber(redis.call('GET', countKey) or '0')
            if (currentCount + 1) > maxCount then
                return 1
            end

            local currentAmount = tonumber(redis.call('GET', amountKey) or '0')
            if (currentAmount + txAmount) > maxDailyAmount then
                return 2
            end

            local newCount = redis.call('INCR', countKey)
            if newCount == 1 or redis.call('TTL', countKey) < 0 then
                redis.call('EXPIRE', countKey, hourlyTtl)
            end

            local newAmount = redis.call('INCRBY', amountKey, txAmount)
            if newAmount == txAmount or redis.call('TTL', amountKey) < 0 then
                redis.call('EXPIRE', amountKey, dailyTtl)
            end

            redis.call('SET', resKey, resValue, 'EX', dailyTtl)
            return 0
            """, Long.class);

    /**
     * Releases ONLY the daily amount reservation for the exact bucket captured at reservation time,
     * guarded by single-use deletion of resKey. Hourly attempt counts are intentionally NOT released.
     */
    private static final DefaultRedisScript<Long> RELEASE_VELOCITY_LUA_SCRIPT = new DefaultRedisScript<>("""
            local amountKey = KEYS[1]
            local resKey = KEYS[2]

            local stored = redis.call('GET', resKey)
            if not stored then
                return 0
            end

            local sep = string.find(stored, '|', 1, true)
            if not sep then
                redis.call('DEL', resKey)
                return 0
            end

            local storedBucketKey = string.sub(stored, 1, sep - 1)
            local txAmount = tonumber(string.sub(stored, sep + 1))
            if storedBucketKey ~= amountKey or not txAmount or txAmount <= 0 then
                return 0
            end

            if redis.call('DEL', resKey) ~= 1 then
                return 0
            end

            local currentRaw = redis.call('GET', amountKey)
            if not currentRaw then
                return 0
            end

            local currentAmount = tonumber(currentRaw)
            if currentAmount > txAmount then
                redis.call('DECRBY', amountKey, txAmount)
            else
                redis.call('DEL', amountKey)
            end

            return 1
            """, Long.class);

    private final VelocityRuleRepository velocityRuleRepository;
    private final AmlAlertRepository amlAlertRepository;
    private final VelocityRedisService velocityRedisService;
    private final TransactionTemplate requiresNewTx;

    public RedisVelocityLimiter(
            VelocityRuleRepository velocityRuleRepository,
            AmlAlertRepository amlAlertRepository,
            VelocityRedisService velocityRedisService,
            PlatformTransactionManager transactionManager) {
        this.velocityRuleRepository = velocityRuleRepository;
        this.amlAlertRepository = amlAlertRepository;
        this.velocityRedisService = velocityRedisService;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public VelocityReservation reserveTransfer(UUID actorId, KycTier tier, BigDecimal amount, CurrencyCode currency) {
        return reserveTransferAt(actorId, tier, amount, currency, Instant.now());
    }

    public VelocityReservation reserveTransferAt(
            UUID actorId, KycTier tier, BigDecimal amount, CurrencyCode currency, Instant now) {
        Objects.requireNonNull(actorId, "actorId must not be null");
        Objects.requireNonNull(tier, "tier must not be null");
        Objects.requireNonNull(amount, "amount must not be null");
        Objects.requireNonNull(currency, "currency must not be null");
        Objects.requireNonNull(now, "now must not be null");

        if (amount.signum() <= 0) {
            throw new BadRequestException("Transfer amount must be positive");
        }

        VelocityRuleEntity rule = velocityRuleRepository.findByKycTier(tier)
                .orElseThrow(() -> new ServiceUnavailableException(
                        "Velocity rule unavailable for tier " + tier.name()));

        long txAmountMinorUnits;
        long dailyCapMinorUnits;
        try {
            txAmountMinorUnits = amount.movePointRight(currency.scale()).longValueExact();
            dailyCapMinorUnits = rule.getDailyAmountCap().movePointRight(currency.scale()).longValueExact();
        } catch (ArithmeticException ex) {
            throw new BadRequestException("Invalid decimal precision for currency " + currency.name());
        }

        if (amount.compareTo(rule.getMaxSingleAmount()) > 0) {
            recordAmlAlert("VELOCITY_BREACH", actorId, 80, "MAX_SINGLE_AMOUNT_" + tier.name());
            throw new InsufficientFundsException("Transfer amount exceeds KYC tier single transaction limit");
        }

        long epochHour = now.getEpochSecond() / HOURLY_WINDOW_SECONDS;
        long epochDay = now.getEpochSecond() / DAILY_WINDOW_SECONDS;
        String hourlyKey = hourlyBucketKey(actorId, currency, epochHour);
        String dailyKey = dailyBucketKey(actorId, currency, epochDay);
        UUID reservationId = UUID.randomUUID();
        String resKey = reservationKey(reservationId);
        String reservationRecord = dailyKey + "|" + txAmountMinorUnits;

        Long scriptResult;
        try {
            scriptResult = velocityRedisService.executeVelocityScript(
                    VELOCITY_LUA_SCRIPT,
                    List.of(hourlyKey, dailyKey, resKey),
                    String.valueOf(rule.getHourlyTxCount()),
                    String.valueOf(txAmountMinorUnits),
                    String.valueOf(dailyCapMinorUnits),
                    String.valueOf(HOURLY_WINDOW_SECONDS + TTL_GRACE_SECONDS),
                    String.valueOf(DAILY_WINDOW_SECONDS + TTL_GRACE_SECONDS),
                    reservationRecord);
        } catch (Exception ex) {
            log.warn("Redis velocity check failed closed for actor={} reason={}",
                    PiiMasker.sanitizeLog(actorId.toString()),
                    PiiMasker.sanitizeLog(ex.getClass().getSimpleName()));
            throw new ServiceUnavailableException("Fraud velocity check unavailable; failing closed", ex);
        }

        if (scriptResult == null) {
            throw new ServiceUnavailableException("Fraud velocity check returned null; failing closed");
        }

        if (scriptResult == 1L) {
            recordAmlAlert("VELOCITY_BREACH", actorId, 75, "HOURLY_TX_COUNT_" + tier.name());
            throw new InsufficientFundsException("Transfer exceeds hourly transaction velocity limit");
        }
        if (scriptResult == 2L) {
            recordAmlAlert("VELOCITY_BREACH", actorId, 85, "DAILY_AMOUNT_CAP_" + tier.name());
            throw new InsufficientFundsException("Transfer exceeds daily amount velocity cap");
        }
        if (scriptResult != 0L) {
            throw new ServiceUnavailableException("Unexpected velocity limiter state; failing closed");
        }

        return new VelocityReservation(reservationId, hourlyKey, dailyKey, txAmountMinorUnits);
    }

    @Override
    public void releaseReservation(VelocityReservation reservation) {
        if (reservation == null
                || reservation.reservationId() == null
                || reservation.dailyBucketKey() == null
                || reservation.dailyBucketKey().isBlank()
                || reservation.amountMinorUnits() <= 0) {
            return;
        }
        String resKey = reservationKey(reservation.reservationId());
        try {
            velocityRedisService.executeReleaseScript(
                    RELEASE_VELOCITY_LUA_SCRIPT,
                    List.of(reservation.dailyBucketKey(), resKey));
        } catch (Exception ex) {
            // Never mask the original transfer error (e.g. 422/400/503) if compensating release fails.
            log.warn("Failed to release velocity reservation id={} reason={}",
                    PiiMasker.sanitizeLog(reservation.reservationId().toString()),
                    PiiMasker.sanitizeLog(ex.getClass().getSimpleName()));
        }
    }

    public static String hourlyBucketKey(UUID actorId, CurrencyCode currency, long epochHour) {
        return "fraud:vel:hourly:" + actorId + ":" + currency.name() + ":" + epochHour;
    }

    public static String dailyBucketKey(UUID actorId, CurrencyCode currency, long epochDay) {
        return "fraud:vel:daily:" + actorId + ":" + currency.name() + ":" + epochDay;
    }

    private static String reservationKey(UUID reservationId) {
        return "fraud:vel:res:" + reservationId;
    }

    private void recordAmlAlert(String alertType, UUID actorId, int riskScore, String ruleTriggered) {
        requiresNewTx.executeWithoutResult(status -> amlAlertRepository.save(new AmlAlertEntity(
                UUID.randomUUID(),
                alertType,
                actorId,
                null,
                riskScore,
                ruleTriggered,
                "STR_PENDING",
                "OPEN",
                Instant.now())));
    }
}
