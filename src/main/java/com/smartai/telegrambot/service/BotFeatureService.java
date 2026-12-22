package com.smartai.telegrambot.service;

import com.smartai.telegrambot.feature.BotFeature.Metadata;
import com.smartai.telegrambot.feature.FeatureConfiguration;
import com.smartai.telegrambot.feature.FeatureRegistry;
import com.smartai.telegrambot.feature.groupsearch.GroupSearchHandler;
import com.smartai.telegrambot.feature.groupsearch.GroupSearchSettings;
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

    public record CatalogEntry(
            long id, Metadata metadata, boolean enabled, boolean showKeyboard, boolean available) {}

    @Transactional(readOnly = true)
    public List<CatalogEntry> catalog(long actor, long botId) {
        var enabled = enabled(actor, botId);
        var entries = new ArrayList<CatalogEntry>();
        for (var feature : available()) {
            var code = feature.getFeatureCode();
            var metadata = registry.find(code).orElseThrow().metadata();
            var config = enabled.get(code);
            entries.add(
                    new CatalogEntry(
                            feature.getId(),
                            metadata,
                            config != null,
                            config != null && config.showKeyboard(),
                            registry.available(code, botId)));
        }
        return List.copyOf(entries);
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
        publishAfterCommit(botId, enabled ? List.of() : List.of(code));
    }

    public void updateConfiguration(long actor, long botId, String code, boolean showKeyboard) {
        requireManaged(actor, botId);
        var row =
                assignments
                        .findById(assignmentId(botId, code, true))
                        .orElseThrow(() -> new IllegalArgumentException("Feature is not assigned"));
        row.setShowKeyboard(showKeyboard);
    }

    private FeatureConfiguration defaults(String code) {
        return registry.find(code)
                .map(feature -> feature.defaultConfiguration())
                .orElseThrow(
                        () -> new IllegalArgumentException("Feature has no configurable settings"));
    }

    private BotFeature configuredAssignment(long actor, long botId, String code) {
        requireManaged(actor, botId);
        return assignments
                .findByCode(botId, code)
                .filter(BotFeature::isEnabled)
                .orElseThrow(() -> new IllegalArgumentException("Feature is disabled"));
    }

    @Transactional(readOnly = true)
    public FeatureConfiguration configuration(long actor, long botId, String code) {
        return configuredAssignment(actor, botId, code).configuration(defaults(code));
    }

    public void updateConfiguration(long actor, long botId, String code, String option) {
        var row = configuredAssignment(actor, botId, code);
        row.configure(row.configuration(defaults(code)).select(option));
    }

    public void resetConfiguration(long actor, long botId, String code) {
        var row = configuredAssignment(actor, botId, code);
        defaults(code);
        row.resetConfiguration();
    }

    public void copyConfiguration(long actor, long source, long target, String code) {
        if (source == target) throw new IllegalArgumentException("Choose a different target bot");
        var destination = configuredAssignment(actor, target, code);
        destination.configure(configuration(actor, source, code));
    }

    @Transactional(readOnly = true)
    public GroupSearchSettings searchDefaults(long actor, long botId) {
        return (GroupSearchSettings) configuration(actor, botId, GroupSearchHandler.CODE);
    }

    public void updateSearchDefault(long actor, long botId, String option) {
        updateConfiguration(actor, botId, GroupSearchHandler.CODE, option);
    }

    void initializeRegistration(long actor, Bot target, Long sourceId) {
        if (target.getStatus() != Status.PENDING || target.getOwner().getTelegramUserId() != actor)
            throw new SecurityException("Bot access denied");
        if (sourceId == null) {
            registry.assignDefaults(target.getId());
            return;
        }
        applyConfiguration(target.getId(), sourceId, enabled(actor, sourceId), null);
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
        var disabled = applyConfiguration(target, source, values, selected);
        publishAfterCommit(target, disabled);
    }

    public void copyEnabled(long actor, long sourceId, long targetId) {
        if (sourceId == targetId)
            throw new IllegalArgumentException("Choose a different target bot");
        requireManaged(actor, targetId);
        var source = enabled(actor, sourceId);
        var disabled = applyConfiguration(targetId, sourceId, source, source.keySet());
        publishAfterCommit(targetId, disabled);
    }

    private List<String> applyConfiguration(
            long target,
            Long sourceId,
            Map<String, FeatureRegistry.Enabled> source,
            Set<String> selected) {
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
        for (var feature : registry.metadata()) {
            String code = feature.code();
            if (selected != null && !selected.contains(code)) continue;
            var defaults = registry.find(code).orElseThrow().defaultConfiguration();
            if (defaults == null) continue;
            if (sourceId == null) {
                assignments.findByCode(target, code).ifPresent(BotFeature::resetConfiguration);
            } else if (source.containsKey(code)) {
                var settings =
                        assignments
                                .findByCode(sourceId, code)
                                .orElseThrow()
                                .configuration(defaults);
                assignments.findByCode(target, code).orElseThrow().configure(settings);
            }
        }
        return disabled;
    }

    private void publishAfterCommit(long botId, List<String> disabled) {
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        for (String code : disabled)
                            registry.find(code).orElseThrow().onDisabled(botId);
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
