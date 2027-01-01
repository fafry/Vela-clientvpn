package com.velavpn.client.data.db

import androidx.compose.runtime.Immutable
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Relation
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Immutable
data class SubscriptionWithNodes(
    @Embedded val subscription: SubscriptionEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "subscriptionId",
    )
    val nodes: List<ServerNodeEntity>,
)

@Dao
interface SubscriptionDao {
    @Transaction
    @Query("SELECT * FROM subscriptions ORDER BY id ASC")
    fun observeSubscriptionsWithNodes(): Flow<List<SubscriptionWithNodes>>

    @Transaction
    @Query("SELECT * FROM subscriptions ORDER BY id ASC")
    suspend fun getSubscriptionsWithNodesOnce(): List<SubscriptionWithNodes>

    @Query("SELECT * FROM subscriptions WHERE url = :url LIMIT 1")
    suspend fun findByUrl(url: String): SubscriptionEntity?

    @Query("SELECT * FROM subscriptions WHERE id = :id LIMIT 1")
    suspend fun findById(id: Long): SubscriptionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(sub: SubscriptionEntity): Long

    @Update
    suspend fun update(sub: SubscriptionEntity)

    @Delete
    suspend fun delete(sub: SubscriptionEntity)

    @Query("DELETE FROM subscriptions")
    suspend fun deleteAll()
}

@Dao
interface ServerNodeDao {
    @Query("SELECT * FROM server_nodes WHERE subscriptionId = :subId ORDER BY sortOrder ASC, id ASC")
    suspend fun getBySubscription(subId: Long): List<ServerNodeEntity>

    @Query("SELECT COUNT(*) FROM server_nodes WHERE subscriptionId = :subId")
    suspend fun countBySubscription(subId: Long): Int

    @Query("SELECT id FROM server_nodes WHERE subscriptionId = :subId")
    suspend fun getIdsBySubscription(subId: Long): List<Long>

    @Query("SELECT * FROM server_nodes WHERE id = :nodeId LIMIT 1")
    suspend fun findById(nodeId: Long): ServerNodeEntity?

    @Query("SELECT * FROM server_nodes ORDER BY sortOrder ASC, id ASC")
    fun observeAllNodes(): Flow<List<ServerNodeEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(nodes: List<ServerNodeEntity>): List<Long>

    @Update
    suspend fun updateAll(nodes: List<ServerNodeEntity>)

    @Update
    suspend fun update(node: ServerNodeEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(node: ServerNodeEntity): Long

    @Query("DELETE FROM server_nodes WHERE subscriptionId = :subId")
    suspend fun deleteForSubscription(subId: Long)

    @Query("DELETE FROM server_nodes WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query("UPDATE server_nodes SET latencyMs = :latencyMs WHERE id = :nodeId")
    suspend fun updateLatency(nodeId: Long, latencyMs: Int?)

    @Transaction
    suspend fun updateLatenciesBatch(updates: Map<Long, Int?>) {
        for ((id, ms) in updates) {
            updateLatency(id, ms)
        }
    }

    @Query("DELETE FROM server_nodes WHERE id = :nodeId")
    suspend fun deleteById(nodeId: Long)
}

@Dao
interface RoutingRuleDao {
    @Query("SELECT * FROM routing_rules ORDER BY id DESC")
    fun observeAll(): Flow<List<RoutingRuleEntity>>

    @Query("SELECT * FROM routing_rules ORDER BY id DESC")
    suspend fun getAllOnce(): List<RoutingRuleEntity>

    @Query("SELECT * FROM routing_rules WHERE enabled = 1 ORDER BY id DESC")
    suspend fun getEnabledRulesOnce(): List<RoutingRuleEntity>

    @Query("SELECT * FROM routing_rules WHERE LOWER(pattern) = LOWER(:pattern) AND matchType = :matchType LIMIT 1")
    suspend fun findByPatternAndType(pattern: String, matchType: String): RoutingRuleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(rule: RoutingRuleEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(rules: List<RoutingRuleEntity>)

    @Update
    suspend fun update(rule: RoutingRuleEntity)

    @Update
    suspend fun updateAll(rules: List<RoutingRuleEntity>)

    @Delete
    suspend fun delete(rule: RoutingRuleEntity)

    @Query("DELETE FROM routing_rules")
    suspend fun deleteAll()
}

@Dao
interface ProxyChainDao {
    @Query("SELECT * FROM proxy_chains ORDER BY createdAt DESC, id DESC")
    fun observeAll(): Flow<List<ProxyChainEntity>>

    @Query("SELECT * FROM proxy_chains ORDER BY createdAt DESC, id DESC")
    suspend fun getAllOnce(): List<ProxyChainEntity>

    @Query("SELECT * FROM proxy_chains WHERE id = :chainId LIMIT 1")
    suspend fun findById(chainId: Long): ProxyChainEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(chain: ProxyChainEntity): Long

    @Update
    suspend fun update(chain: ProxyChainEntity)

    @Delete
    suspend fun delete(chain: ProxyChainEntity)

    @Query("DELETE FROM proxy_chains WHERE entryNodeId IN (:nodeIds) OR exitNodeId IN (:nodeIds)")
    suspend fun deleteByNodeIds(nodeIds: List<Long>)

    @Query("SELECT * FROM proxy_chains WHERE entryNodeId IN (:nodeIds) OR exitNodeId IN (:nodeIds)")
    suspend fun findByNodeIds(nodeIds: List<Long>): List<ProxyChainEntity>

    @Query("DELETE FROM proxy_chains")
    suspend fun deleteAll()
}

@Database(
    entities = [
        SubscriptionEntity::class,
        ServerNodeEntity::class,
        RoutingRuleEntity::class,
        ProxyChainEntity::class,
    ],
    version = 5,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun subscriptionDao(): SubscriptionDao
    abstract fun serverNodeDao(): ServerNodeDao
    abstract fun routingRuleDao(): RoutingRuleDao
    abstract fun proxyChainDao(): ProxyChainDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE server_nodes ADD COLUMN rawFormat TEXT")
                db.execSQL("ALTER TABLE server_nodes ADD COLUMN preferredCore TEXT")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS proxy_chains (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        entryNodeId INTEGER NOT NULL,
                        exitNodeId INTEGER NOT NULL,
                        createdAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE subscriptions ADD COLUMN sendHwid INTEGER")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_subscriptions_url ON subscriptions(url)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_routing_rules_pattern_matchType ON routing_rules(pattern, matchType)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_proxy_chains_entryNodeId ON proxy_chains(entryNodeId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_proxy_chains_exitNodeId ON proxy_chains(exitNodeId)")
            }
        }
    }
}
