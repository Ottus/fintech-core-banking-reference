package com.fintech.core.transfer.internal;

import com.fintech.core.auth.KycTier;
import com.fintech.core.fraud.FraudCheckApi;
import com.fintech.core.fraud.KillSwitchService;
import com.fintech.core.fraud.VelocityReservation;
import com.fintech.core.shared.CorrelationContext;
import com.fintech.core.shared.CurrencyCode;
import com.fintech.core.shared.DomainExceptions.ServiceUnavailableException;
import com.fintech.core.transfer.internal.TransferDtos.TransferResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.UUID;

@Service
public class TransferGuardService {

    private final FraudCheckApi fraudCheckApi;
    private final KillSwitchService killSwitchService;
    private final JsonMapper jsonMapper;

    public TransferGuardService(
            FraudCheckApi fraudCheckApi,
            KillSwitchService killSwitchService,
            JsonMapper jsonMapper) {
        this.fraudCheckApi = fraudCheckApi;
        this.killSwitchService = killSwitchService;
        this.jsonMapper = jsonMapper;
    }

    public VelocityReservation checkPreExecutionGuards(
            TransferType transferType,
            UUID actorId,
            KycTier kycTier,
            BigDecimal amount,
            CurrencyCode currency) {
        if (transferType == TransferType.NIP_OUTBOUND && killSwitchService.isNipOutboundHalted()) {
            throw new ServiceUnavailableException("NIP outbound transfers are temporarily halted");
        }
        return fraudCheckApi.reserveTransfer(actorId, kycTier, amount, currency);
    }

    public void releaseVelocityReservation(VelocityReservation reservation) {
        fraudCheckApi.releaseReservation(reservation);
    }

    public String serializeResponse(TransferResponse response) {
        return jsonMapper.writeValueAsString(response);
    }

    public String serializeProblem(int status, String title, String detail) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.valueOf(status), detail);
        pd.setTitle(title);
        pd.setProperty("correlationId", CorrelationContext.correlationIdOrDefault());
        return jsonMapper.writeValueAsString(pd);
    }
}
