package com.smartai.telegrambot.persistence;

import jakarta.persistence.*;

@Entity
@Table(name = "features")
public class Feature {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String featureCode;

    private String displayName;

    private String description;

    @Enumerated(EnumType.STRING)
    private Status status;

    protected Feature() {}

    public Feature(String featureCode, String displayName, String description, Status status) {
        this.featureCode = featureCode;
        this.displayName = displayName;
        this.description = description;
        this.status = status;
    }

    public Long getId() {
        return id;
    }

    public String getFeatureCode() {
        return featureCode;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getDescription() {
        return description;
    }

    public Status getStatus() {
        return status;
    }

    public void setStatus(Status status) {
        this.status = status;
    }
}
