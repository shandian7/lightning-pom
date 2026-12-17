package com.lightningpom.core.pipeline;

import java.util.UUID;

/** The notification channel and template a NOTIFY stage config names. */
public record StageConfigNotify(UUID channelId, String templateId) {}
