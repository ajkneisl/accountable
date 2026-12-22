package api

import features.competition.CompetitionGoalRevisions
import features.competition.CompetitionGoals
import features.competition.CompetitionMembers
import features.competition.Competitions
import features.goals.GoalRevisions
import features.goals.Goals
import features.habits.HabitCheckins
import features.habits.Habits
import integrations.AppleFitnessWorkouts
import integrations.AppleHealthImports
import integrations.api.IntegrationTables
import integrations.api.UserIntegrations
import features.feed.FeedCommentLikes
import features.feed.FeedCommentMentions
import features.feed.FeedComments
import features.feed.FeedLikes
import features.feed.FeedPostGoals
import features.feed.FeedPostMentions
import features.feed.FeedPosts
import features.feedback.Feedback
import features.moderation.UserReports
import notifications.NotificationOptOuts
import notifications.NotificationSends
import notifications.PushDevices
import auth.PasswordResets
import auth.UserIdentities
import user.RefreshTokens
import user.Users
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KClass
import kotlin.reflect.KFunction
import kotlin.reflect.KParameter
import kotlin.reflect.full.findAnnotation
import kotlin.reflect.full.primaryConstructor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import org.jetbrains.exposed.sql.Column
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.Transaction
import org.jetbrains.exposed.sql.transactions.transaction

/**
 * Initialize the connection pool and create any missing schema.
 *
 * Reads `DATABASE_URL`, `DATABASE_USER`, and `DATABASE_PASSWORD` from the environment, falling back
 * to a local Postgres for development. Must be called once at application startup before any
 * [transaction] or [suspendTransaction] block.
 */
fun initDb() {
    val config =
        HikariConfig().apply {
            jdbcUrl =
                System.getenv("DATABASE_URL") ?: "jdbc:postgresql://localhost:5432/accountable"
            // Homebrew's Postgres creates a superuser named after the OS user and trusts local
            // connections, so no password is needed by default.
            username = System.getenv("DATABASE_USER") ?: System.getProperty("user.name")
            password = System.getenv("DATABASE_PASSWORD") ?: ""

            driverClassName = "org.postgresql.Driver"
            maximumPoolSize = 10
            isAutoCommit = false
            transactionIsolation = "TRANSACTION_REPEATABLE_READ"

            validate()
        }

    Database.connect(HikariDataSource(config))
    transaction {
        SchemaUtils.create(
            Users,
            RefreshTokens,
            PasswordResets,
            UserIdentities,
            UserIntegrations,
            Goals,
            GoalRevisions,
            Habits,
            HabitCheckins,
            Competitions,
            CompetitionMembers,
            CompetitionGoals,
            CompetitionGoalRevisions,
            AppleFitnessWorkouts,
            AppleHealthImports,
            PushDevices,
            NotificationOptOuts,
            NotificationSends,
            *IntegrationTables.all.toTypedArray(),
            FeedPosts,
            FeedPostGoals,
            FeedPostMentions,
            FeedLikes,
            FeedComments,
            FeedCommentMentions,
            FeedCommentLikes,
            UserReports,
            Feedback,
        )
        // create() skips tables that already exist, so columns added later need adding by hand.
        exec("ALTER TABLE goals ADD COLUMN IF NOT EXISTS color VARCHAR(16)")
        exec("ALTER TABLE goals ADD COLUMN IF NOT EXISTS min_workout_min BIGINT")
        exec("ALTER TABLE goals ADD COLUMN IF NOT EXISTS required_days INTEGER NOT NULL DEFAULT 127")
        exec("ALTER TABLE habits ADD COLUMN IF NOT EXISTS required_days INTEGER NOT NULL DEFAULT 127")
        exec("ALTER TABLE competition_goals ADD COLUMN IF NOT EXISTS min_workout_min BIGINT")
        exec("ALTER TABLE goals ADD COLUMN IF NOT EXISTS workout_types TEXT")
        exec("ALTER TABLE competition_goals ADD COLUMN IF NOT EXISTS workout_types TEXT")
        exec("ALTER TABLE users ADD COLUMN IF NOT EXISTS color VARCHAR(16)")
        exec("ALTER TABLE users ADD COLUMN IF NOT EXISTS feed_details BOOLEAN NOT NULL DEFAULT TRUE")
        exec("ALTER TABLE users ADD COLUMN IF NOT EXISTS display_token VARCHAR(128) UNIQUE")
        exec("ALTER TABLE users ADD COLUMN IF NOT EXISTS avatar_version BIGINT")
        exec("ALTER TABLE users ADD COLUMN IF NOT EXISTS is_admin BOOLEAN NOT NULL DEFAULT FALSE")
        exec("ALTER TABLE users ADD COLUMN IF NOT EXISTS totp_secret VARCHAR(64)")
        exec("ALTER TABLE users ADD COLUMN IF NOT EXISTS totp_enabled_at BIGINT")
        exec("ALTER TABLE users ADD COLUMN IF NOT EXISTS totp_last_step BIGINT")
        exec("ALTER TABLE users ADD COLUMN IF NOT EXISTS last_active_at BIGINT")
        exec("ALTER TABLE users ADD COLUMN IF NOT EXISTS bio VARCHAR(160)")
        exec("ALTER TABLE user_reports ADD COLUMN IF NOT EXISTS bio VARCHAR(160)")
        exec("ALTER TABLE users ADD COLUMN IF NOT EXISTS profile_goals BOOLEAN NOT NULL DEFAULT TRUE")
        exec("ALTER TABLE apple_fitness_workouts ADD COLUMN IF NOT EXISTS photo_id UUID")
        exec(
            "ALTER TABLE feed_posts ADD COLUMN IF NOT EXISTS competition_id UUID " +
                "REFERENCES competitions(id) ON DELETE CASCADE"
        )
        exec("ALTER TABLE apple_fitness_workouts ADD COLUMN IF NOT EXISTS heart_rate_avg BIGINT")
        exec("ALTER TABLE apple_fitness_workouts ADD COLUMN IF NOT EXISTS heart_rate_max BIGINT")
        exec("ALTER TABLE apple_fitness_workouts ADD COLUMN IF NOT EXISTS distance_meters BIGINT")
        exec("ALTER TABLE apple_fitness_workouts ADD COLUMN IF NOT EXISTS device VARCHAR(64)")
        exec("ALTER TABLE apple_fitness_workouts ADD COLUMN IF NOT EXISTS source_app VARCHAR(64)")
        exec("ALTER TABLE apple_fitness_workouts ADD COLUMN IF NOT EXISTS caption VARCHAR(280)")
        exec("ALTER TABLE feed_comments ADD COLUMN IF NOT EXISTS photo_ids TEXT")
        exec("ALTER TABLE user_reports ADD COLUMN IF NOT EXISTS comment_id UUID")
        exec("ALTER TABLE user_reports ADD COLUMN IF NOT EXISTS comment VARCHAR(280)")
        exec("ALTER TABLE user_reports ADD COLUMN IF NOT EXISTS photo_id UUID")
        exec("ALTER TABLE user_reports ADD COLUMN IF NOT EXISTS post_id UUID")
        exec("ALTER TABLE user_reports ADD COLUMN IF NOT EXISTS post_text VARCHAR(500)")
        exec("ALTER TABLE user_reports ADD COLUMN IF NOT EXISTS post_photos INTEGER")
        exec("ALTER TABLE user_reports ADD COLUMN IF NOT EXISTS resolution VARCHAR(16)")
        exec("ALTER TABLE user_reports ADD COLUMN IF NOT EXISTS resolved_at BIGINT")
        exec(
            "ALTER TABLE user_reports ADD COLUMN IF NOT EXISTS resolved_by UUID " +
                "REFERENCES users(id) ON DELETE SET NULL"
        )
        exec("ALTER TABLE competitions ADD COLUMN IF NOT EXISTS icon VARCHAR(32)")
        exec("ALTER TABLE competitions ADD COLUMN IF NOT EXISTS picture_version BIGINT")
        exec("ALTER TABLE refresh_tokens ADD COLUMN IF NOT EXISTS replaces VARCHAR(128)")
        exec("ALTER TABLE integrations_github ADD COLUMN IF NOT EXISTS repos TEXT")
        exec("ALTER TABLE integrations_github ADD COLUMN IF NOT EXISTS private_commits BIGINT NOT NULL DEFAULT 0")
        exec("ALTER TABLE integrations_leetcode ADD COLUMN IF NOT EXISTS solves TEXT")
        // Android: FCM tokens are longer than APNs', and each device names its push service.
        exec("ALTER TABLE push_devices ALTER COLUMN token TYPE VARCHAR(512)")
        exec("ALTER TABLE push_devices ADD COLUMN IF NOT EXISTS platform VARCHAR(16) NOT NULL DEFAULT 'IOS'")
        migrateGoalIDs()
        exec("ALTER TABLE goals ADD COLUMN IF NOT EXISTS name VARCHAR(40)")
        exec("ALTER TABLE competition_goals ADD COLUMN IF NOT EXISTS name VARCHAR(40)")
        exec("ALTER TABLE goals ADD COLUMN IF NOT EXISTS position INTEGER NOT NULL DEFAULT 0")
        exec("ALTER TABLE competition_goals ADD COLUMN IF NOT EXISTS position INTEGER NOT NULL DEFAULT 0")
        exec("ALTER TABLE goals ADD COLUMN IF NOT EXISTS icon VARCHAR(32)")
        exec("ALTER TABLE competition_goals ADD COLUMN IF NOT EXISTS icon VARCHAR(32)")
    }
}

/**
 * Goals were keyed by owner, integration, metric and period, which allowed one goal per metric.
 * Give each its own ID, and point their earlier versions at it. Idempotent; Postgres only.
 */
internal fun Transaction.migrateGoalIDs() {
    giveGoalsIDs("goals", "user_id")
    giveGoalsIDs("competition_goals", "competition_id")
    pointRevisionsAtGoals("goal_revisions", "goals", "user_id", "valid_until")
    pointRevisionsAtGoals("competition_goal_revisions", "competition_goals", "competition_id", "edited_at")
}

/**
 * Give each row of the goal table [table] its own `id`, and make that its primary key in place of
 * the owner ([ownerColumn]), integration, metric and period. Idempotent.
 */
private fun Transaction.giveGoalsIDs(table: String, ownerColumn: String) {
    exec("ALTER TABLE $table ADD COLUMN IF NOT EXISTS id UUID")
    // Not gen_random_uuid(), which needs Postgres 13.
    exec("UPDATE $table SET id = md5(random()::text || clock_timestamp()::text)::uuid WHERE id IS NULL")
    exec("ALTER TABLE $table ALTER COLUMN id SET NOT NULL")
    exec(primaryKeyOn(table, "id", "id"))
    exec("CREATE INDEX IF NOT EXISTS ${table}_$ownerColumn ON $table ($ownerColumn)")
}

/**
 * Point each row of the revision table [revisions] at the goal in [goals] it's an earlier version
 * of, by the owner ([ownerColumn]), integration, metric and period that named it before goals had
 * IDs; then key it by that goal and [timeColumn]. A revision whose goal is gone is dropped.
 * Idempotent: rows that already point at a goal are left alone.
 */
private fun Transaction.pointRevisionsAtGoals(
    revisions: String,
    goals: String,
    ownerColumn: String,
    timeColumn: String,
) {
    exec("ALTER TABLE $revisions ADD COLUMN IF NOT EXISTS goal_id UUID")
    exec(
        "UPDATE $revisions r SET goal_id = g.id FROM $goals g " +
            "WHERE r.goal_id IS NULL AND g.$ownerColumn = r.$ownerColumn AND g.integration = r.integration " +
            "AND g.metric = r.metric AND g.period = r.period"
    )
    exec("DELETE FROM $revisions WHERE goal_id IS NULL")
    exec("ALTER TABLE $revisions ALTER COLUMN goal_id SET NOT NULL")
    exec(primaryKeyOn(revisions, "goal_id", "goal_id, $timeColumn"))
    exec("CREATE INDEX IF NOT EXISTS ${revisions}_$ownerColumn ON $revisions ($ownerColumn)")
}

/**
 * SQL that makes [columns] [table]'s primary key, unless its primary key already includes
 * [marker], a column only the new key has.
 */
private fun primaryKeyOn(table: String, marker: String, columns: String): String =
    """
    DO $$
    DECLARE pk text;
    BEGIN
        SELECT conname INTO pk FROM pg_constraint WHERE conrelid = '$table'::regclass AND contype = 'p';
        IF pk IS NOT NULL AND NOT EXISTS (
            SELECT 1 FROM pg_constraint c
            JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = ANY (c.conkey)
            WHERE c.conrelid = '$table'::regclass AND c.contype = 'p' AND a.attname = '$marker'
        ) THEN
            EXECUTE format('ALTER TABLE %I DROP CONSTRAINT %I', '$table', pk);
            pk := NULL;
        END IF;
        IF pk IS NULL THEN
            ALTER TABLE $table ADD PRIMARY KEY ($columns);
        END IF;
    END $$
    """
        .trimIndent()

/** Run an Exposed [transaction] from a coroutine without blocking the calling dispatcher. */
suspend fun <T> suspendTransaction(block: Transaction.() -> T): T =
    withContext(Dispatchers.IO) { transaction(statement = block) }

/**
 * Marks a data class as the row-shape of an Exposed [Table] for use with [toEntity].
 *
 * The referenced [table] must be a singleton `object`, since [toEntity] retrieves it via
 * `KClass.objectInstance`.
 *
 * @property table The Exposed [Table] this data class maps to.
 */
@Target(AnnotationTarget.CLASS) annotation class MappedTable(val table: KClass<out Table>)

/** Cache of resolved tables keyed by entity class, populated lazily by [resolveTable]. */
@PublishedApi internal val tableAnnotationCache = ConcurrentHashMap<KClass<*>, Table>()

/**
 * Resolve the [Table] for an entity class via its [MappedTable] annotation, caching the result.
 *
 * @throws IllegalStateException if [kClass] has no [MappedTable] or the referenced table is not an
 *   `object`.
 */
@PublishedApi
internal fun resolveTable(kClass: KClass<*>): Table =
    tableAnnotationCache.getOrPut(kClass) {
        val annotation =
            kClass.findAnnotation<MappedTable>()
                ?: error(
                    "${kClass.simpleName} has no @MappedTable annotation and no table was provided"
                )

        annotation.table.objectInstance
            ?: error("@MappedTable table for ${kClass.simpleName} must be an object")
    }

/**
 * Pre-computed plan for materializing an entity from a [ResultRow].
 *
 * @property params Per-parameter mapping with the resolved column and whether it must be
 *   JSON-decoded.
 * @property constructor The primary constructor invoked via [KFunction.callBy].
 */
@PublishedApi
internal data class EntityMapping(val params: List<ParamMapping>, val constructor: KFunction<Any>)

/**
 * One constructor parameter resolved against an Exposed [Column].
 *
 * @property param The constructor parameter that will receive the column value.
 * @property column The [Column] holding the source value in the [ResultRow].
 * @property isJsonCollection True for `List` / `Set` / `Map` parameters whose stored value is a
 *   JSON string and must be decoded before being passed to the constructor.
 */
@PublishedApi
internal data class ParamMapping(
    val param: KParameter,
    val column: Column<*>,
    val isJsonCollection: Boolean,
)

/** Cache of [EntityMapping]s keyed by `(entity class, table)` so reflection runs once per pair. */
@PublishedApi
internal val entityMappingCache = ConcurrentHashMap<Pair<KClass<*>, Table>, EntityMapping>()

/**
 * Build the [EntityMapping] for [kClass] against [table] by walking the primary constructor and
 * matching each parameter to a column whose snake_case name matches the parameter name.
 *
 * @throws IllegalStateException if [kClass] has no primary constructor or a required parameter has
 *   no matching column.
 */
@PublishedApi
internal fun buildEntityMapping(kClass: KClass<*>, table: Table): EntityMapping {
    val constructor =
        kClass.primaryConstructor ?: error("${kClass.simpleName} has no primary constructor")
    val columnsByName = table.columns.associateBy { it.name.snakeToCamel().lowercase() }
    val params =
        constructor.parameters.mapNotNull { param ->
            val column = columnsByName[param.name!!.lowercase()]
            if (column == null) {
                if (param.isOptional) return@mapNotNull null
                error("No column found for parameter '${param.name}' in table '${table.tableName}'")
            }
            val isJsonCollection =
                param.type.classifier in listOf(List::class, Set::class, Map::class, HashMap::class)
            ParamMapping(param, column, isJsonCollection)
        }
    return EntityMapping(params, constructor)
}

/**
 * Maps a [ResultRow] into a data class [T] annotated with [MappedTable].
 *
 * Column names are matched to constructor parameters via snake_case → camelCase. Pass [table]
 * explicitly to map from a join or alias.
 *
 * @param table Override the table resolved from [T]'s [MappedTable] annotation. Useful when reading
 *   from a join or aliased table whose columns are otherwise unreachable.
 * @return A populated instance of [T].
 */
inline fun <reified T : Any> ResultRow.toEntity(table: Table? = null): T {
    val resolvedTable = table ?: resolveTable(T::class)
    val mapping =
        entityMappingCache.getOrPut(T::class to resolvedTable) {
            buildEntityMapping(T::class, resolvedTable)
        }
    val args = HashMap<KParameter, Any?>(mapping.params.size)
    for (pm in mapping.params) {
        val value = this[pm.column]
        args[pm.param] =
            if (pm.isJsonCollection && value is String) {
                Json.decodeFromString(serializer(pm.param.type), value)
            } else {
                value
            }
    }
    @Suppress("UNCHECKED_CAST")
    return mapping.constructor.callBy(args) as T
}

/**
 * Convert a `snake_case` identifier to `camelCase` for matching against constructor parameter
 * names.
 */
private fun String.snakeToCamel(): String =
    split("_")
        .mapIndexed { i, s -> if (i == 0) s else s.replaceFirstChar { it.uppercase() } }
        .joinToString("")
