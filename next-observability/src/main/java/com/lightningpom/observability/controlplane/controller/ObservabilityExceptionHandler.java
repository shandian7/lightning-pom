/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.observability.controlplane.controller;

import com.lightningpom.core.agent.AgentNotFoundException;
import com.lightningpom.core.alert.AlertChannelNotFoundException;
import com.lightningpom.core.alert.AlertChannelTakenException;
import com.lightningpom.core.alert.AlertDeliveryNotFoundException;
import com.lightningpom.core.alert.AlertRuleNotFoundException;
import com.lightningpom.core.alert.AlertRuleTakenException;
import com.lightningpom.observability.core.monitor.MonitorItemNotFoundException;
import com.lightningpom.observability.core.monitor.MonitorNameTakenException;
import com.lightningpom.platform.controlplane.error.ErrorView;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * This service's own answers for the refusals its use cases raise.
 *
 * <p>Every other service grew its advice with its controllers; this one predates the split and inherited none,
 * so a delete that found nothing escaped as a container 500 while the contract says the same thing a browser
 * reading an empty page expects - 404, two fields, no stack. The codes are the contract's; the message is the
 * use case's, which already knows how to say "no such channel" without explaining the store.
 */
@RestControllerAdvice
@Order(0)
public class ObservabilityExceptionHandler {

    @ExceptionHandler({
        AgentNotFoundException.class,
        AlertChannelNotFoundException.class,
        AlertRuleNotFoundException.class,
        AlertDeliveryNotFoundException.class,
        MonitorItemNotFoundException.class
    })
    public ResponseEntity<ErrorView> noSuchRow(RuntimeException refused) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorView(refused.getMessage(), "NOT_FOUND"));
    }

    @ExceptionHandler({AlertChannelTakenException.class, AlertRuleTakenException.class, MonitorNameTakenException.class
    })
    public ResponseEntity<ErrorView> nameTaken(RuntimeException refused) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(refused.getMessage(), "NAME_TAKEN"));
    }
}
