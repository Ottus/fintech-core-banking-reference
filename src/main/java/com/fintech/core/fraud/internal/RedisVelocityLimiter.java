package com.fintech.core.fraud.internal;

import com.fintech.core.auth.KycTier;
import com.fintech.core.fraud.FraudCheckApi;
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
    private static final long HOURLY_WINDOW_SECONDS = 3600L;
    private static final long DAILY_WINDOW_SECONDS = 86400L;

    private static final DefaultRedisScript<Long> VELOCITY_LUA_SCRIPT = new DefaultRedisScript<>("""
            local countKey = KEYS[1]
            local amountKey = KEYS[2]
            local maxCount = tonumber(ARGV[1])
            local txAmount = tonumber(ARGV[2])
            local maxDailyAmount = tonumber(ARGV[3])
            local hourlyTtl = tonumber(ARGV[4])
            local dailyTtl = tonumber(ARGV[5])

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

            return 0
            """, Long.class);

    private static final DefaultRedisScript<Long> RELEASE_VELOCITY_LUA_SCRIPT = new DefaultRedisScript<>("""
            local countKey = KEYS[1]
            local amountKey = KEYS[2]
            local txAmount = tonumber(ARGV[1])

            local currentCount = tonumber(redis.call('GET', countKey) or '0')
            if currentCount > 1 then
                redis.call('DECR', countKey)
            else
                redis.call('DEL', countKey)
            end

            local currentAmount = tonumber(redis.call('GET', amountKey) or '0')
            if currentAmount > txAmount then
                redis.call('DECRBY', amountKey, txAmount)
            else
                redis.call('DEL', amountKey)
            end

            return 0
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
    public void evaluateTransfer(UUID actorId, KycTier tier, BigDecimal amount, CurrencyCode currency) {
        Objects.requireNonNull(actorId, "actorId must not be null");
        Objects.requireNonNull(tier, "tier must not be null");
        Objects.requireNonNull(amount, "amount must not be null");
        Objects.requireNonNull(currency, "currency must not be null");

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

        String hourlyKey = "fraud:vel:hourly:" + actorId + ":" + currency.name();
        String dailyKey = "fraud:vel:daily:" + actorId + ":" + currency.name();

        Long scriptResult;
        try {
            scriptResult = velocityRedisService.executeVelocityScript(
                    VELOCITY_LUA_SCRIPT,
                    List.of(hourlyKey, dailyKey),
                    String.valueOf(rule.getHourlyTxCount()),
                    String.valueOf(txAmountMinorUnits),
                    String.valueOf(dailyCapMinorUnits),
                    String.valueOf(HOURLY_WINDOW_SECONDS),
                    String.valueOf(DAILY_WINDOW_SECONDS));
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
    }

    @Override
    public void releaseReservation(UUID actorId, BigDecimal amount, CurrencyCode currency) {
        if (actorId == null || amount == null || currency == null || amount.signum() <= 0) {
            return;
        }
        long txAmountMinorUnits;
        try {
            txAmountMinorUnits = amount.movePointRight(currency.scale()).longValueExact();
        } catch (ArithmeticException ex) {
            log.warn("Skipping velocity release due to invalid precision for actor={}",
                    PiiMasker.sanitizeLog(actorId.toString()));
            return;
        }
        String hourlyKey = "fraud:vel:hourly:" + actorId + ":" + currency.name();
        String dailyKey = "fraud:vel:daily:" + actorId + ":" + currency.name();
        try {
            velocityRedisService.executeReleaseScript(
                    RELEASE_VELOCITY_LUA_SCRIPT,
                    List.of(hourlyKey, dailyKey),
                    String.valueOf(txAmountMinorUnits));
        } catch (Exception ex) {
            // Never mask the original transfer error (e.g. 422/400/503) if compensating release fails.
            log.warn("Failed to release velocity reservation for actor={} reason={}",
                    PiiMasker.sanitizeLog(actorId.toString()),
                    PiiMasker.sanitizeLog(ex.getClass().getSimpleName()));
        }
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
