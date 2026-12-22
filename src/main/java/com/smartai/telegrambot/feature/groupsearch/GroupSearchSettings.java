package com.smartai.telegrambot.feature.groupsearch;

import com.smartai.telegrambot.feature.FeatureConfiguration;
import com.smartai.telegrambot.feature.groupsearch.GroupSearchProvider.Scope;
import java.util.List;

public record GroupSearchSettings(Scope defaultScope, int pageSize, boolean hideFlagged)
        implements FeatureConfiguration {
    public static final List<Integer> PAGE_SIZES = List.of(3, 5, 10);
    public static final GroupSearchSettings DEFAULT = new GroupSearchSettings(Scope.ALL, 5, true);

    public GroupSearchSettings {
        if (defaultScope == null || !PAGE_SIZES.contains(pageSize))
            throw new IllegalArgumentException("Invalid Group Search settings");
    }

    @Override
    public GroupSearchSettings select(String option) {
        if (option == null) throw new IllegalArgumentException("Select a Group Search option");
        return switch (option) {
            case "HIDE", "SHOW" ->
                    new GroupSearchSettings(defaultScope, pageSize, option.equals("HIDE"));
            case "ALL", "GROUPS", "CHANNELS" ->
                    new GroupSearchSettings(Scope.valueOf(option), pageSize, hideFlagged);
            case "3", "5", "10" ->
                    new GroupSearchSettings(defaultScope, Integer.parseInt(option), hideFlagged);
            default -> throw new IllegalArgumentException("Unknown Group Search option");
        };
    }
}
