package com.smartai.telegrambot.persistence;

import java.util.List;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface GroupSearchResultRepository
        extends Repository<GroupSearchResult, GroupSearchResult.Key> {
    @Modifying
    @Query(
            value =
                    """
        insert into group_search_results(query_id,public_chat_id,result_position)
        select :queryId, id, :position from telegram_public_chats where telegram_chat_id=:chatId
        """,
            nativeQuery = true)
    void append(long queryId, long chatId, int position);

    @Query(
            """
        select c from GroupSearchResult r join TelegramPublicChat c on c.id=r.id.publicChatId
        join GroupSearchQuery q on q.id=r.id.queryId
        where q.botId=:botId and q.id=:queryId and c.availabilityStatus='AVAILABLE'
        order by r.resultPosition
        """)
    List<TelegramPublicChat> available(long botId, long queryId);
}
