package org.odk.platform.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ExplicitMappingMutationLockServiceTest {
    private EmbeddedDatabase database;
    private JdbcTemplate jdbc;
    private ExplicitMappingMutationLockService locks;
    private DataSourceTransactionManager transactionManager;
    private UUID projectId, actorId, reviewerId, signerId, roleId, formId, versionId;

    @BeforeEach
    void setUp() {
        database = new EmbeddedDatabaseBuilder().generateUniqueName(true)
                .setType(EmbeddedDatabaseType.H2).build();
        jdbc = new JdbcTemplate(database);
        transactionManager = new DataSourceTransactionManager(database);
        locks = new ExplicitMappingMutationLockService(jdbc);
        jdbc.execute("CREATE TABLE projects (id UUID PRIMARY KEY)");
        jdbc.execute("CREATE TABLE app_users (id UUID PRIMARY KEY)");
        jdbc.execute("CREATE TABLE users (id UUID PRIMARY KEY)");
        jdbc.execute("CREATE TABLE roles (id UUID PRIMARY KEY)");
        jdbc.execute("CREATE TABLE project_members (id UUID PRIMARY KEY, project_id UUID NOT NULL, user_id UUID NOT NULL, role_id UUID NOT NULL)");
        jdbc.execute("CREATE TABLE xforms (id UUID PRIMARY KEY, project_id UUID NOT NULL)");
        jdbc.execute("CREATE TABLE form_versions (id UUID PRIMARY KEY, form_id UUID NOT NULL)");
        projectId=UUID.randomUUID(); actorId=UUID.randomUUID(); reviewerId=UUID.randomUUID();
        signerId=UUID.randomUUID(); roleId=UUID.randomUUID(); formId=UUID.randomUUID();
        versionId=UUID.randomUUID();
        jdbc.update("INSERT INTO projects(id) VALUES (?)", projectId);
        jdbc.update("INSERT INTO app_users(id) VALUES (?)", actorId);
        jdbc.update("INSERT INTO users(id) VALUES (?)", reviewerId);
        jdbc.update("INSERT INTO users(id) VALUES (?)", signerId);
        jdbc.update("INSERT INTO roles(id) VALUES (?)", roleId);
        jdbc.update("INSERT INTO project_members(id,project_id,user_id,role_id) VALUES (?,?,?,?)",
                UUID.randomUUID(), projectId, reviewerId, roleId);
        jdbc.update("INSERT INTO project_members(id,project_id,user_id,role_id) VALUES (?,?,?,?)",
                UUID.randomUUID(), projectId, signerId, roleId);
        jdbc.update("INSERT INTO xforms(id,project_id) VALUES (?,?)", formId, projectId);
        jdbc.update("INSERT INTO form_versions(id,form_id) VALUES (?,?)", versionId, formId);
    }

    @AfterEach
    void tearDown() {
        if (database != null) database.shutdown();
    }

    @Test
    void projectParentLockSerializesConcurrentMutationTransactions() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch firstLocked = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        CountDownLatch secondLocked = new CountDownLatch(1);
        try {
            var first = executor.submit(() -> new TransactionTemplate(transactionManager).execute(status -> {
                locks.lockProject(projectId);
                firstLocked.countDown();
                try {
                    if (!releaseFirst.await(5, TimeUnit.SECONDS))
                        throw new IllegalStateException("Timed out waiting to release project lock");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
                return null;
            }));
            assertTrue(firstLocked.await(5, TimeUnit.SECONDS));

            var second = executor.submit(() -> {
                secondStarted.countDown();
                return new TransactionTemplate(transactionManager).execute(status -> {
                    locks.lockProject(projectId);
                    secondLocked.countDown();
                    return null;
                });
            });
            assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
            assertFalse(secondLocked.await(250, TimeUnit.MILLISECONDS),
                    "Second writer must wait while the first holds the project parent lock");
            releaseFirst.countDown();
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
            assertEquals(0, secondLocked.getCount());
        } finally {
            releaseFirst.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void allInvalidatingIdentityAndSchemaRowsCanBeLockedInTheDocumentedOrder() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            locks.lockProject(projectId);
            locks.lockMobileActor(actorId);
            locks.lockWebUsers(List.of(reviewerId, signerId));
            locks.lockReviewerRoles(projectId, List.of(reviewerId, signerId));
            locks.lockProjectForForm(formId);
            locks.lockProjectForVersion(versionId);
        });
    }

    @Test
    void missingProjectOrIdentityFailsClosed() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            assertThrows(IllegalStateException.class, () -> locks.lockProject(UUID.randomUUID()));
            assertThrows(IllegalStateException.class, () -> locks.lockMobileActor(UUID.randomUUID()));
            assertThrows(IllegalStateException.class,
                    () -> locks.lockWebUsers(List.of(reviewerId, UUID.randomUUID())));
        });
    }
}
