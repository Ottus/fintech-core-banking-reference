package com.fintech.core.fraud.internal;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
class VelocityRedisService {

    private final StringRedisTemplate stringRedisTemplate;

    VelocityRedisService(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    Long executeVelocityScript(
            DefaultRedisScript<Long> script,
            List<String> keys,
            String hourlyTxCount,
            String txAmountMinorUnits,
            String dailyCapMinorUnits,
            String hourlyWindowSeconds,
            String dailyWindowSeconds) {
        return stringRedisTemplate.execute(
                script,
                keys,
                hourlyTxCount,
                txAmountMinorUnits,
                dailyCapMinorUnits,
                hourlyWindowSeconds,
                dailyWindowSeconds);
    }

    Long executeReleaseScript(
            DefaultRedisScript<Long> script,
            List<String> keys,
            String txAmountMinorUnits) {
        return stringRedisTemplate.execute(script, keys, txAmountMinorUnits);
    }
}
