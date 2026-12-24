package com.fairdrop.cs.domain;

/** Lifetime of the MCP transport sessions opened by one ACP mount. */
public interface MountTransports {
    void activate(String tokenHash);

    void revoke(String tokenHash);
}
