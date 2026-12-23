package com.smartai.telegrambot;

import static com.smartai.telegrambot.feature.groupsearch.GroupSearchProvider.Scope.*;
import static com.smartai.telegrambot.feature.groupsearch.GroupSearchService.Source.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.smartai.telegrambot.feature.groupsearch.*;
import com.smartai.telegrambot.feature.groupsearch.GroupSearchProvider.*;
import com.smartai.telegrambot.persistence.*;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(
        properties = {
            "telegram.bot.token=",
            "telegram.tdlib.enabled=false",
            "telegram.group-search.cache-ttl=5m",
            "telegram.group-search.result-limit=10"
        })
@ActiveProfiles("database")
@Timeout(20)
class GroupSearchPersistenceTest {
    private static final String KEY =
            Base64.getEncoder().encodeToString(new SecureRandom().generateSeed(32));
    private static final Instant SYNCED = Instant.parse("2026-01-01T12:00:00Z");

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        GroupSearchProvider mockProvider() {
            return mock(
                    GroupSearchProvider.class,
                    withSettings().mockMaker(org.mockito.MockMakers.SUBCLASS));
        }

        @Bean(destroyMethod = "close")
        EmbeddedPostgres postgres() throws IOException {
            return EmbeddedPostgres.builder().start();
        }

        @Bean
        DataSource dataSource(EmbeddedPostgres postgres) {
            return postgres.getPostgresDatabase();
        }
    }

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("bot.encryption.key", () -> KEY);
    }

    @Autowired GroupSearchFavouriteRepository favourites;
    @Autowired BotUserRepository users;
    @Autowired GroupSearchService service;
    @Autowired GroupSearchProvider provider;
    @Autowired JdbcTemplate jdbc;
    @Autowired GroupSearchQueryRepository queries;
    @Autowired GroupSearchResultRepository results;
    @Autowired TelegramPublicChatRepository chats;
    @Autowired TransactionTemplate transactions;

    @Autowired
    @Qualifier("groupSearchExecutor")
    Executor executor;

    @Autowired BotOwnerRepository owners;
    @Autowired BotRepository bots;
    long first;
    long second;

    @BeforeEach
    void createBots() {
        reset(provider);
        jdbc.execute("truncate bot_owners, telegram_public_chats restart identity cascade");
        var owner = owners.save(new BotOwner(100, Status.ACTIVE));
        first = bot(owner, 201);
        second = bot(owner, 202);
    }

    private long bot(BotOwner owner, long id) {
        return bots.save(
                        new Bot(
                                owner,
                                id,
                                "bot" + id,
                                "Bot",
                                "test-token",
                                BotType.MANAGED,
                                Status.ACTIVE,
                                UpdateMode.LONG_POLLING,
                                null))
                .getId();
    }

    private GroupSearchService anotherService(int limit) {
        return new GroupSearchService(
                provider,
                queries,
                results,
                chats,
                transactions,
                executor,
                limit,
                Duration.ofMinutes(5),
                KEY);
    }

    private PublicChat chat(long id) {
        return new PublicChat(
                -1000000000000L - id,
                id,
                "Chat " + id,
                "public_" + id,
                "https://t.me/public_" + id,
                "About",
                PublicChat.Type.GROUP,
                20,
                true,
                false,
                false,
                SYNCED);
    }

    private GroupSearchService.Response search(long bot, String keywords) {
        return service.search(bot, keywords, ALL).toCompletableFuture().join();
    }

    private int count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Integer.class);
    }

    private void expire(long botId) {
        jdbc.update(
                "update group_search_queries set created_at=now()-interval '6 minutes',expires_at=now()-interval '1 minute' where bot_id=?",
                botId);
    }

    @Test
    void missThenNormalizedHitPreservesOrderWithoutPersonalHistory() {
        var query = new Query("Café Java", ALL);
        when(provider.search(query))
                .thenAnswer(
                        call -> {
                            assertThat(
                                            TransactionSynchronizationManager
                                                    .isActualTransactionActive())
                                    .isFalse();
                            return CompletableFuture.completedFuture(
                                    new Results(List.of(chat(1), chat(3), chat(1), chat(2))));
                        });
        var fresh = search(first, "  Cafe\u0301  Java ");
        assertThat(fresh.source()).isEqualTo(TELEGRAM);
        var hit = search(first, "Café Java");
        assertThat(hit.source()).isEqualTo(CACHE);
        assertThat(hit.results().chats()).containsExactly(chat(1), chat(3), chat(2));
        assertThat(hit.results()).isEqualTo(fresh.results());
        verify(provider).search(query);
        assertThat(count("group_search_queries")).isOne();
        assertThat(count("telegram_public_chats")).isEqualTo(3);
        assertThat(count("group_search_results")).isEqualTo(3);
        assertThat(
                        jdbc.queryForObject(
                                "select octet_length(normalized_query)=32 and expires_at-created_at=interval '5 minutes' from group_search_queries",
                                Boolean.class))
                .isTrue();
        assertThatThrownBy(
                        () ->
                                jdbc.update(
                                        "insert into group_search_results select query_id,public_chat_id,99 from group_search_results limit 1"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("update group_search_results set result_position=0"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void expirationReplacesMappingsAndUpsertsNewerNullableMetadata() {
        var updated =
                new PublicChat(
                        chat(1).chatId(),
                        1L,
                        "New",
                        null,
                        null,
                        null,
                        PublicChat.Type.GROUP,
                        null,
                        null,
                        null,
                        null,
                        SYNCED.plusSeconds(20));
        when(provider.search(any(Query.class)))
                .thenAnswer(
                        call ->
                                CompletableFuture.completedFuture(
                                        new Results(List.of(chat(1), chat(2)))));
        search(first, "java");
        var originalId =
                jdbc.queryForObject(
                        "select id from telegram_public_chats where telegram_supergroup_id=1",
                        Long.class);
        expire(first);
        when(provider.search(any(Query.class)))
                .thenReturn(CompletableFuture.completedFuture(new Results(List.of(updated))));
        var replacement = search(first, "java");
        assertThat(replacement.source()).isEqualTo(TELEGRAM);
        assertThat(replacement.results().chats()).containsExactly(updated);
        assertThat(count("group_search_queries")).isOne();
        assertThat(count("group_search_results")).isOne();
        assertThat(
                        jdbc.queryForObject(
                                "select id from telegram_public_chats where telegram_supergroup_id=1",
                                Long.class))
                .isEqualTo(originalId);
        when(provider.search(any(Query.class)))
                .thenReturn(CompletableFuture.completedFuture(new Results(List.of(chat(1)))));
        search(second, "other");
        assertThat(search(first, "java").results().chats()).containsExactly(updated);
        service.cleanup();
        assertThat(count("telegram_public_chats")).isOne();
    }

    @Test
    void isolatesBotScopeSearchTypeAndLimitButSharesPublicMetadata() {
        when(provider.search(any(Query.class)))
                .thenReturn(CompletableFuture.completedFuture(new Results(List.of(chat(7)))));
        search(first, "java");
        search(second, "java");
        service.search(first, "java", GROUPS).toCompletableFuture().join();
        anotherService(5).search(first, "java", ALL).toCompletableFuture().join();
        verify(provider, times(4)).search(any(Query.class));
        assertThat(count("group_search_queries")).isEqualTo(4);
        assertThat(count("telegram_public_chats")).isOne();
        assertThat(
                        jdbc.queryForObject(
                                "select count(distinct normalized_query) from group_search_queries",
                                Integer.class))
                .isEqualTo(2);
        expire(first);
        service.cleanup();
        assertThat(count("group_search_queries")).isOne();
        assertThat(count("group_search_results")).isOne();
        assertThat(search(second, "java").source()).isEqualTo(CACHE);
        jdbc.update("update telegram_public_chats set availability_status='UNAVAILABLE'");
        assertThat(search(second, "java").results().chats()).isEmpty();
        jdbc.update("delete from bots where id=?", second);
        service.cleanup();
        assertThat(count("telegram_public_chats")).isZero();
        assertThat(count("group_search_results")).isZero();
    }

    @Test
    void failedProviderDoesNotCacheAnEmptyResult() {
        var query = new Query("java", ALL);
        when(provider.search(query))
                .thenReturn(CompletableFuture.failedFuture(new TimeoutException()));
        assertThatThrownBy(() -> search(first, "java")).hasCauseInstanceOf(TimeoutException.class);
        assertThat(count("group_search_queries")).isZero();
        when(provider.search(query))
                .thenReturn(CompletableFuture.completedFuture(new Results(List.of())));
        assertThat(search(first, "java").source()).isEqualTo(TELEGRAM);
        var hit = search(first, "java");
        assertThat(hit.source()).isEqualTo(CACHE);
        assertThat(hit.results().chats()).isEmpty();
        verify(provider, times(2)).search(query);
    }

    @Test
    void concurrentWritersUseOneEntryAndLocalRequestsShareTheProviderCall() throws Exception {
        var calls = new CountDownLatch(2);
        var outside = new CompletableFuture<Results>();
        when(provider.search(any(Query.class)))
                .thenAnswer(
                        call -> {
                            calls.countDown();
                            return outside;
                        });
        var firstCall = service.search(first, "java", ALL);
        var shared = service.search(first, " java ", ALL);
        var other = anotherService(10).search(first, "java", ALL);
        assertThat(calls.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(count("group_search_queries")).isZero();
        outside.complete(new Results(List.of(chat(3), chat(2))));
        var a = firstCall.toCompletableFuture().join();
        var b = other.toCompletableFuture().join();
        assertThat(shared.toCompletableFuture().join()).isEqualTo(a);
        assertThat(List.of(a.source(), b.source())).containsExactlyInAnyOrder(CACHE, TELEGRAM);
        assertThat(a.results()).isEqualTo(b.results());
        assertThat(count("group_search_queries")).isOne();
        assertThat(count("group_search_results")).isEqualTo(2);
        assertThat(count("telegram_public_chats")).isEqualTo(2);
        verify(provider, times(2)).search(any(Query.class));
    }

    @Test
    void retentionEvictsOldestEntriesPerBot() {
        jdbc.update(
                """
        insert into group_search_queries(bot_id,normalized_query,search_type,result_limit,created_at,expires_at)
        select ?,decode(lpad(to_hex(n),64,'0'),'hex'),'ALL',10,now()-interval '1 minute',now()+interval '4 minutes'
        from generate_series(1,500) n
        """,
                first);
        when(provider.search(any(Query.class)))
                .thenReturn(CompletableFuture.completedFuture(new Results(List.of())));
        search(first, "new");
        assertThat(count("group_search_queries")).isEqualTo(500);
        assertThat(jdbc.queryForObject("select min(id) from group_search_queries", Long.class))
                .isEqualTo(2L);
    }

    @Test
    void favouritesRequireOwnershipAndSurviveCacheCleanupUntilLastRemoval() {
        when(provider.search(any(Query.class)))
                .thenReturn(
                        CompletableFuture.completedFuture(new Results(List.of(chat(1), chat(2)))));
        search(first, "java");
        long id = chat(1).chatId();
        var page = org.springframework.data.domain.PageRequest.of(0, 1);
        users.register(first, 55);
        assertThat(favourites.saveChat(first, 55, id)).isOne();
        assertThat(favourites.saveChat(first, 55, id)).isZero();
        assertThat(favourites.saveChat(first, 55, chat(2).chatId())).isOne();
        assertThat(favourites.saved(first, 55, page).getTotalElements()).isEqualTo(2);
        assertThat(favourites.saved(first, 55, page).map(TelegramPublicChat::toPublicChat))
                .containsExactly(chat(2));
        assertThat(favourites.saved(second, 55, page)).isEmpty();
        assertThatThrownBy(() -> favourites.saveChat(second, 55, id))
                .isInstanceOf(DataIntegrityViolationException.class);
        users.register(second, 55);
        assertThat(favourites.saveChat(second, 55, id)).isOne();
        assertThat(favourites.removeChat(first, 56, id)).isZero();
        assertThat(favourites.removeChat(first, 55, id)).isOne();
        assertThat(favourites.removeChat(first, 55, id)).isZero();
        expire(first);
        service.cleanup();
        assertThat(count("telegram_public_chats")).isEqualTo(2);
        assertThat(favourites.saved(second, 55, page).map(TelegramPublicChat::toPublicChat))
                .containsExactly(chat(1));
        assertThat(favourites.removeChat(second, 55, id)).isOne();
        service.cleanup();
        assertThat(count("telegram_public_chats")).isOne();
        assertThat(count("group_search_favourites")).isOne();
    }

    @Test
    void migratesV11SettingsWithoutChangingAssignmentsOrKeyboardVisibility() {
        var source = jdbc.getDataSource();
        Flyway.configure().dataSource(source).schemas("upgrade_v11").target("11").load().migrate();
        jdbc.update("insert into upgrade_v11.bot_owners select * from bot_owners");
        jdbc.update("insert into upgrade_v11.bots select * from bots");
        jdbc.update(
                "insert into upgrade_v11.features(feature_code,display_name,status) values('group_search','Group Search','ACTIVE'),('help','Help','ACTIVE')");
        jdbc.update(
                "insert into upgrade_v11.bot_features(bot_id,feature_id,enabled,show_keyboard) values(?,1,false,false),(?,1,true,true),(?,2,true,false)",
                first,
                second,
                first);
        jdbc.update(
                "insert into upgrade_v11.group_search_settings values(?,'CHANNELS',3,false)",
                first);
        var latest = Flyway.configure().dataSource(source).schemas("upgrade_v11").load();
        assertThat(latest.migrate().migrationsExecuted).isEqualTo(2);
        assertThat(
                        jdbc.queryForObject(
                                """
            select not enabled and not show_keyboard and configuration =
                '{"defaultScope":"CHANNELS","pageSize":3,"hideFlagged":false}'::jsonb
            from upgrade_v11.bot_features where bot_id=? and feature_id=1
            """,
                                Boolean.class,
                                first))
                .isTrue();
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from upgrade_v11.bot_features where enabled and configuration='{}'",
                                Integer.class))
                .isEqualTo(2);
        assertThatThrownBy(
                        () -> jdbc.update("update upgrade_v11.bot_features set configuration='[]'"))
                .isInstanceOf(DataIntegrityViolationException.class);
        latest.validate();
    }

    @Test
    void upgradesPopulatedV8AndValidatesWithoutChangingBots() {
        var config = Flyway.configure().dataSource(jdbc.getDataSource()).schemas("upgrade_v8");
        config.target("8").load().migrate();
        jdbc.update("insert into upgrade_v8.bot_owners select * from bot_owners");
        jdbc.update("insert into upgrade_v8.bots select * from bots");
        var latest =
                Flyway.configure().dataSource(jdbc.getDataSource()).schemas("upgrade_v8").load();
        assertThat(latest.migrate().migrationsExecuted).isEqualTo(5);
        latest.validate();
        assertThat(latest.migrate().migrationsExecuted).isZero();
        assertThat(
                        jdbc.queryForList(
                                "select telegram_bot_id from upgrade_v8.bots order by id",
                                Long.class))
                .containsExactly(201L, 202L);
        assertThat(count("upgrade_v8.group_search_queries")).isZero();
    }
}
