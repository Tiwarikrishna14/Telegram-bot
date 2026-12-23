package com.smartai.telegrambot.persistence;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartai.telegrambot.feature.FeatureConfiguration;
import jakarta.persistence.*;
import java.time.Instant;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

@Entity
@DynamicUpdate
@Table(name = "bot_features")
public class BotFeature {
    private static final ObjectMapper JSON =
            JsonMapper.builder()
                    .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
                    .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                    .enable(
                            DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                            DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
                    .build();

    @JdbcTypeCode(SqlTypes.JSON)
    private ObjectNode configuration = JSON.createObjectNode();

    @EmbeddedId private BotFeatureId id;

    private boolean enabled;
    private boolean showKeyboard = true;

    @CreationTimestamp
    @Column(updatable = false)
    private Instant createdAt;

    @UpdateTimestamp private Instant updatedAt;

    protected BotFeature() {}

    public BotFeature(BotFeatureId id, boolean enabled) {
        this.id = id;
        this.enabled = enabled;
    }

    public BotFeatureId getId() {
        return id;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isShowKeyboard() {
        return showKeyboard;
    }

    public void setShowKeyboard(boolean value) {
        showKeyboard = value;
    }

    public <T extends FeatureConfiguration> T configuration(T defaults) {
        if (configuration.isEmpty()) return defaults;
        ObjectNode merged = JSON.valueToTree(defaults);
        merged.setAll(configuration);
        @SuppressWarnings("unchecked")
        T value = (T) JSON.convertValue(merged, defaults.getClass());
        return value;
    }

    public void configure(FeatureConfiguration settings) {
        configuration = JSON.valueToTree(settings);
    }

    public void resetConfiguration() {
        configuration = JSON.createObjectNode();
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
