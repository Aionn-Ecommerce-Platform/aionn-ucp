package com.aionn.ucp.adapter.rest.controller;

import com.aionn.ucp.application.dto.event.UcpOrderEvent;
import com.aionn.ucp.infrastructure.webhook.UcpOrderEventListener;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/ucp")
@RequiredArgsConstructor
public class UcpInternalEventController {

    private final UcpOrderEventListener orderEventListener;

    @PostMapping("/events")
    public ResponseEntity<Void> receive(@RequestBody UcpOrderEvent event) {
        orderEventListener.onEvent(event);
        return ResponseEntity.accepted().build();
    }
}
