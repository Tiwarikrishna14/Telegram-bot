package com.smartai.telegrambot.controller;

import com.smartai.telegrambot.exception.TelegramApiException;
import com.smartai.telegrambot.service.BotEditService;
import com.smartai.telegrambot.service.BotRegistrationService;
import com.smartai.telegrambot.service.WebhookConfirmationRequired;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("database")
@RequestMapping("/api/bots/registrations")
public class BotRegistrationController {
    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(BotRegistrationController.class);
    private final BotEditService edits;
    private final BotRegistrationService service;
    private final Map<String, Long> owners = new HashMap<>();

    public BotRegistrationController(
            BotRegistrationService service,
            BotEditService edits,
            @Value("${bot.registration.keys:}") String keys) {
        this.service = service;
        this.edits = edits;
        if (keys.isBlank()) return;
        for (String entry : keys.split(",")) {
            if (!entry.matches("[1-9][0-9]{0,17}:[a-f0-9]{64}"))
                throw new IllegalArgumentException("Invalid registration key mapping");
            var parts = entry.split(":");
            if (owners.putIfAbsent(parts[1], Long.valueOf(parts[0])) != null)
                throw new IllegalArgumentException("Duplicate registration key");
        }
    }

    @GetMapping({"/new", "/form.js", "/edit", "/edit.js"})
    public ResponseEntity<?> form(HttpServletRequest request) {
        if (!request.isSecure()) return error(403, "HTTPS_REQUIRED");
        boolean script = request.getRequestURI().endsWith(".js");
        String resource =
                request.getRequestURI().matches(".*/edit(\\.js)?")
                        ? (script ? "edit.js" : "edit.html")
                        : (script ? "form.js" : "new.html");
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(
                        "Content-Security-Policy",
                        "default-src 'none'; script-src 'self'; style-src 'unsafe-inline'; connect-src 'self'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'")
                .header("Referrer-Policy", "no-referrer")
                .header("X-Content-Type-Options", "nosniff")
                .contentType(
                        MediaType.parseMediaType(
                                script
                                        ? "text/javascript;charset=UTF-8"
                                        : "text/html;charset=UTF-8"))
                .body(new ClassPathResource("registration/" + resource));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> register(
            HttpServletRequest servlet, @RequestBody BotRegistrationService.Request request) {
        long owner = authenticate(servlet);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.register(owner, request));
    }

    private long authenticate(HttpServletRequest servlet) {
        if (!servlet.isSecure())
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "HTTPS_REQUIRED");
        String header = servlet.getHeader(HttpHeaders.AUTHORIZATION);
        Long owner =
                header != null && header.startsWith("Bearer ")
                        ? owners.get(digest(header.substring(7)))
                        : null;
        if (owner == null)
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED");
        return owner;
    }

    @GetMapping("/{id:[0-9]+}")
    public ResponseEntity<?> view(HttpServletRequest servlet, @PathVariable long id) {
        long owner = authenticate(servlet);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(edits.view(owner, id));
    }

    @PostMapping(value = "/{id:[0-9]+}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> update(
            HttpServletRequest servlet,
            @PathVariable long id,
            @RequestBody BotEditService.Edit edit) {
        long owner = authenticate(servlet);
        edits.apply(owner, id, edit);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(edits.view(owner, id));
    }

    private String digest(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @ExceptionHandler(WebhookConfirmationRequired.class)
    ResponseEntity<?> confirmation(WebhookConfirmationRequired e) {
        return ResponseEntity.status(409)
                .cacheControl(CacheControl.noStore())
                .body(
                        Map.of(
                                "error",
                                "WEBHOOK_CONFIRMATION_REQUIRED",
                                "fingerprint",
                                e.fingerprint()));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<?> failure(Exception e) {
        if (e instanceof TelegramApiException api
                && Integer.valueOf(429).equals(api.getStatusCode())) {
            return ResponseEntity.status(429)
                    .cacheControl(CacheControl.noStore())
                    .header(
                            HttpHeaders.RETRY_AFTER,
                            String.valueOf(
                                    api.getRetryAfter() == null
                                            ? 1
                                            : Math.max(api.getRetryAfter(), 1)))
                    .body(Map.of("error", "TELEGRAM_RATE_LIMITED"));
        }
        return switch (e) {
            case ResponseStatusException response ->
                    error(response.getStatusCode().value(), response.getReason());
            case BotEditService.SyncFailed failure -> error(502, "SAVED_LOCALLY_SYNC_FAILED");
            case SecurityException denied -> error(403, "ACCESS_DENIED");
            case BotRegistrationService.Conflict conflict -> error(409, "REGISTRATION_CONFLICT");
            case OptimisticLockingFailureException conflict -> error(409, "REGISTRATION_CONFLICT");
            case DataIntegrityViolationException conflict -> error(409, "REGISTRATION_CONFLICT");
            case HttpMessageNotReadableException malformed -> error(400, "INVALID_REQUEST");
            case IllegalArgumentException invalid -> error(400, "INVALID_CONFIGURATION");
            case TelegramApiException api ->
                    Integer.valueOf(401).equals(api.getStatusCode())
                                    || Integer.valueOf(404).equals(api.getStatusCode())
                            ? error(400, "TOKEN_REJECTED")
                            : error(502, "TELEGRAM_REQUEST_FAILED");
            default -> {
                log.error("Bot registration failed ({})", e.getClass().getSimpleName());
                yield error(500, "REGISTRATION_FAILED");
            }
        };
    }

    private ResponseEntity<?> error(int status, String code) {
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(Map.of("error", code));
    }
}
