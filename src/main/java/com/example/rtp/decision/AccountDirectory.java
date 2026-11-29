package com.example.rtp.decision;

import java.util.Optional;

/**
 * Port to the core banking system: the status of a debtor account on our book.
 * Empty means we don't hold that account. Production needs a real adapter; without one
 * (and without rtp.decision.account-directory=stub) the application refuses to start.
 */
public interface AccountDirectory {

    Optional<AccountStatus> lookup(String iban);
}
