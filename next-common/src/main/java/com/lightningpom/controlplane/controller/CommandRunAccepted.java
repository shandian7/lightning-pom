package com.lightningpom.controlplane.controller;

import java.util.UUID;

/** The answer to a 202 start: the id every later poll is addressed by. */
public record CommandRunAccepted(UUID runId) {}
