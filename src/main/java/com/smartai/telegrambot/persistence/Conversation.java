package com.smartai.telegrambot.persistence;

import jakarta.persistence.*;

@Entity
@Table(name = "conversations")
public class Conversation {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Embedded private BotUserId owner;
    private String selectedFeature;
    private String pendingAction;

    protected Conversation() {}

    public Conversation(BotUserId owner) {
        this.owner = owner;
    }

    public Long getId() {
        return id;
    }

    public String getSelectedFeature() {
        return selectedFeature;
    }

    public void setSelectedFeature(String feature) {
        selectedFeature = feature;
    }

    public String getPendingAction() {
        return pendingAction;
    }

    public void setPendingAction(String action) {
        pendingAction = action;
    }
}
