package com.smartai.telegrambot.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface BotRepository extends Repository<Bot, Long> {
    @EntityGraph(attributePaths = "owner")
    List<Bot> findAll();

    @Modifying
    @Query(
            """
        update Bot b set b.status=FAILED,b.revision=b.revision+1
        where b.telegramBotId=:telegramId and b.status=PENDING and b.updatedAt<:cutoff
        """)
    void expireRegistration(long telegramId, Instant cutoff);

    Bot save(Bot entity);

    Optional<Bot> findById(Long id);

    Optional<Bot> findByTelegramBotId(long telegramBotId);

    @Query(
            """
        select count(b)>0 from Bot b where b.id=:botId and b.botType=MANAGED
        and b.owner.telegramUserId=:actor and b.owner.status=ACTIVE and b.status=ACTIVE
        """)
    boolean ownsActiveManagedBot(long actor, long botId);

    interface Summary {
        long getId();

        String getUsername();

        Status getStatus();

        long getFeatureCount();
    }

    @Query(
            """
        select b.id as id, b.username as username, b.status as status,
           (select count(a) from BotFeature a join Feature f on f.id=a.id.featureId
             where a.id.botId=b.id and a.enabled=true and f.status=ACTIVE) as featureCount
        from Bot b where b.botType=MANAGED and b.owner.telegramUserId=:actor
          and b.owner.status=ACTIVE and (:activeOnly=false or b.status=ACTIVE)
        order by b.id desc
        """)
    Slice<Summary> managed(long actor, boolean activeOnly, Pageable pageable);

    @Query(
            """
        select b from Bot b where b.id=:id and b.botType=MANAGED
          and b.owner.telegramUserId=:actor and b.owner.status=ACTIVE
        """)
    Optional<Bot> managedById(long actor, long id);

    void delete(Bot bot);
}
