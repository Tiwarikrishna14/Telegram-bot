package com.smartai.telegrambot.persistence;

import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface GroupSearchQueryRepository extends Repository<GroupSearchQuery, Long> {
    GroupSearchQuery save(GroupSearchQuery query);

    @Query(
            value =
                    """
        select id from group_search_queries where bot_id=:botId and normalized_query=:digest
            and search_type=:scope and result_limit=:resultLimit and expires_at > statement_timestamp()
        for share
        """,
            nativeQuery = true)
    Optional<Long> findValid(long botId, byte[] digest, String scope, int resultLimit);

    @Query(value = "select id from bots where id=:botId for no key update", nativeQuery = true)
    Optional<Long> lockBot(long botId);

    @Modifying
    @Query(
            value =
                    """
        delete from group_search_queries where bot_id=:botId and
            (expires_at <= statement_timestamp() or id in (
                select id from group_search_queries where bot_id=:botId
                order by created_at desc, id desc offset 499))
        """,
            nativeQuery = true)
    void makeRoom(long botId);

    @Modifying
    @Query(
            value =
                    """
        delete from group_search_queries where id in (
            select id from group_search_queries where expires_at <= statement_timestamp()
            order by expires_at,id limit 500 for update skip locked)
        """,
            nativeQuery = true)
    int deleteExpired();
}
