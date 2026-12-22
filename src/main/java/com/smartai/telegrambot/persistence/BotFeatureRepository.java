package com.smartai.telegrambot.persistence;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.transaction.annotation.Transactional;

public interface BotFeatureRepository extends Repository<BotFeature, BotFeatureId> {
    BotFeature save(BotFeature entity);

    Optional<BotFeature> findById(BotFeatureId id);

    @Query(
            """
        select a from BotFeature a join Feature f on f.id=a.id.featureId
        where a.id.botId=:botId and f.featureCode=:code and f.status=ACTIVE
        """)
    Optional<BotFeature> findByCode(long botId, String code);

    List<BotFeature> findByIdBotId(long botId);

    interface Enabled {
        String getCode();

        boolean getShowKeyboard();
    }

    @Query(
            """
        select f.featureCode as code, a.showKeyboard as showKeyboard
        from BotFeature a join Feature f on f.id=a.id.featureId
        join Bot b on b.id=a.id.botId
        where b.id=:botId and a.enabled=true and f.status=ACTIVE
        and b.status=:status and b.owner.status=ACTIVE
        """)
    List<Enabled> enabled(long botId, Status status);

    @Transactional
    @Modifying
    @Query(
            value =
                    """
        insert into bot_features (bot_id,feature_id,enabled)
        select :botId, id, true from features where feature_code in (:codes)
        on conflict (bot_id,feature_id) do nothing
        """,
            nativeQuery = true)
    void initializeDefaults(long botId, Collection<String> codes);

    @Modifying(flushAutomatically = true)
    @Query(
            value =
                    """
        insert into bot_features (bot_id, feature_id, enabled, show_keyboard)
        select :botId, id, :enabled, :keyboard from features
        where status='ACTIVE' and feature_code in (:codes)
        on conflict (bot_id, feature_id) do update
        set enabled=excluded.enabled, show_keyboard=excluded.show_keyboard
        """,
            nativeQuery = true)
    void configure(long botId, Collection<String> codes, boolean enabled, boolean keyboard);

    void deleteByIdBotId(long botId);
}
