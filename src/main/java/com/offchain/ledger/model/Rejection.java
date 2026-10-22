package com.offchain.ledger.model;

/** Why a command was rejected, which decides how it is reported to the caller. */
public enum Rejection {
    /** The command itself is malformed or breaks a double-entry rule. */
    INVALID,
    /** The command is well-formed but conflicts with current state (duplicate account, insufficient funds). */
    CONFLICT
}
