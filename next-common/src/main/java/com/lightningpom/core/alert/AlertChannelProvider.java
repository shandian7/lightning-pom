package com.lightningpom.core.alert;

/**
 * The webhook's payload dialect. All three are one HTTPS POST; the provider only decides the body and, for
 * DingTalk, whether a signature is added. Keeping them as providers rather than kinds is what lets the first
 * slice ship one transport instead of four.
 */
public enum AlertChannelProvider {
    GENERIC,
    DINGTALK,
    WECOM
}
