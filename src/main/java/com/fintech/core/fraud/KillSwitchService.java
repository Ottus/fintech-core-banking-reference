package com.fintech.core.fraud;

public interface KillSwitchService {

    boolean isNipOutboundHalted();

    void setNipOutboundHalted(boolean halted);
}
