package com.smartai.telegrambot.service;

import com.smartai.telegrambot.feature.FeatureRegistry;
import com.smartai.telegrambot.persistence.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
@Profile("database")
@Transactional
public class BotFeatureService {
    private final FeatureRegistry registry;
    private final ObjectProvider<BotRegistry> runtime;
    private final BotRepository bots;
    private final FeatureRepository features;
    private final BotFeatureRepository assignments;

    public BotFeatureService(
            FeatureRegistry registry,
            BotRepository bots,
            FeatureRepository features,
            BotFeatureRepository assignments,
            ObjectProvider<BotRegistry> runtime) {
        this.runtime = runtime;
        this.registry = registry;
        this.bots = bots;
        this.features = features;
        this.assignments = assignments;
    }

    @EventListener(ApplicationStartedEvent.class)
    public void synchronize() {
        for (var metadata : registry.metadata())
            features.synchronize(metadata.code(), metadata.displayName(), metadata.description());
    }

    public List<Feature> available() {
        var active = new HashMap<String, Feature>();
        for (var feature : features.findByStatus(Status.ACTIVE))
            active.put(feature.getFeatureCode(), feature);
        return registry.metadata().stream()
                .map(m -> active.get(m.code()))
                .filter(Objects::nonNull)
                .toList();
    }

    public Map<String, FeatureRegistry.Enabled> enabled(long actor, long botId) {
        requireManaged(actor, botId);
        return registry.enabled(botId);
    }

    public void enable(long actor, long botId, String code) {
        setEnabled(actor, botId, code, true);
    }

    public void disable(long actor, long botId, String code) {
        setEnabled(actor, botId, code, false);
    }

    private void setEnabled(long actor, long botId, String code, boolean enabled) {
        requireManaged(actor, botId);
        var id = assignmentId(botId, code, enabled);
        var row = assignments.findById(id).orElseGet(() -> new BotFeature(id, enabled));
        row.setEnabled(enabled);
        assignments.save(row);
        publishAfterCommit(botId);
    }

    public void updateConfiguration(long actor, long botId, String code, boolean showKeyboard) {
        requireManaged(actor, botId);
        var row =
                assignments
                        .findById(assignmentId(botId, code, true))
                        .orElseThrow(() -> new IllegalArgumentException("Feature is not assigned"));
        row.setShowKeyboard(showKeyboard);
    }

    void initializeRegistration(long actor, Bot target, Long sourceId) {
        if (target.getStatus() != Status.PENDING || target.getOwner().getTelegramUserId() != actor)
            throw new SecurityException("Bot access denied");
        if (sourceId == null) {
            registry.assignDefaults(target.getId());
            return;
        }
        applyConfiguration(target.getId(), enabled(actor, sourceId), null);
    }

    public void replace(
            long actor, long target, Long source, Set<String> selected, boolean confirmed) {
        if (!confirmed || Objects.equals(source, target))
            throw new IllegalArgumentException("Confirm feature replacement");
        requireManaged(actor, target);
        var values = source == null ? null : enabled(actor, source);
        if (selected != null
                && (values == null || selected.isEmpty() || !values.keySet().containsAll(selected)))
            throw new IllegalArgumentException("Select enabled features");
        applyConfiguration(target, values, selected);
        publishAfterCommit(target);
    }

    public void copyEnabled(long actor, long sourceId, long targetId) {
        if (sourceId == targetId)
            throw new IllegalArgumentException("Choose a different target bot");
        requireManaged(actor, targetId);
        var source = enabled(actor, sourceId);
        applyConfiguration(targetId, source, source.keySet());
        publishAfterCommit(targetId);
    }

    private void applyConfiguration(
            long target, Map<String, FeatureRegistry.Enabled> source, Set<String> selected) {
        var disabled = new ArrayList<String>();
        var visible = new ArrayList<String>();
        var hidden = new ArrayList<String>();
        for (var feature : registry.metadata()) {
            String code = feature.code();
            if (selected != null && !selected.contains(code)) continue;
            var config = source == null ? null : source.get(code);
            boolean on = source == null ? feature.enabledByDefault() : config != null;
            if (!on) disabled.add(code);
            else if (config != null && !config.showKeyboard()) hidden.add(code);
            else visible.add(code);
        }
        if (!disabled.isEmpty()) assignments.configure(target, disabled, false, true);
        if (!visible.isEmpty()) assignments.configure(target, visible, true, true);
        if (!hidden.isEmpty()) assignments.configure(target, hidden, true, false);
    }

    private void publishAfterCommit(long botId) {
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        runtime.getObject().refreshCommands(botId);
                    }
                });
    }

    private BotFeatureId assignmentId(long botId, String code, boolean requireActive) {
        if (registry.find(code).isEmpty()) throw new IllegalArgumentException("Unknown feature");
        var feature =
                features.findByFeatureCode(code)
                        .filter(f -> !requireActive || f.getStatus() == Status.ACTIVE)
                        .orElseThrow(() -> new IllegalArgumentException("Unavailable feature"));
        return new BotFeatureId(botId, feature.getId());
    }

    private void requireManaged(long actor, long botId) {
        if (!bots.ownsActiveManagedBot(actor, botId))
            throw new SecurityException("Bot access denied");
    }
}
