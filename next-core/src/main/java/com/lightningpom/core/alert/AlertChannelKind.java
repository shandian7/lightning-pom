package com.lightningpom.core.alert;

/** How a channel leaves the platform: an SMTP conversation or one HTTPS request. */
public enum AlertChannelKind {
    EMAIL,
    WEBHOOK
}
