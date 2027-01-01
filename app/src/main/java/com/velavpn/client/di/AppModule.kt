package com.velavpn.client.di

import android.content.Context
import androidx.room.Room
import com.velavpn.client.BuildConfig
import com.velavpn.client.data.db.AppDatabase
import com.velavpn.client.data.db.ProxyChainDao
import com.velavpn.client.data.db.RoutingRuleDao
import com.velavpn.client.data.db.ServerNodeDao
import com.velavpn.client.data.db.SubscriptionDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
        prettyPrint = false
    }

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): AppDatabase {
        val builder = Room.databaseBuilder(
            context,
            AppDatabase::class.java,
            "vela_vpn.db",
        ).addMigrations(
            AppDatabase.MIGRATION_1_2,
            AppDatabase.MIGRATION_2_3,
            AppDatabase.MIGRATION_3_4,
            AppDatabase.MIGRATION_4_5,
        )
        if (BuildConfig.DEBUG) {
            builder.fallbackToDestructiveMigration()
        }
        return builder.build()
    }

    @Provides
    fun provideSubscriptionDao(db: AppDatabase): SubscriptionDao = db.subscriptionDao()

    @Provides
    fun provideServerNodeDao(db: AppDatabase): ServerNodeDao = db.serverNodeDao()

    @Provides
    fun provideRoutingRuleDao(db: AppDatabase): RoutingRuleDao = db.routingRuleDao()

    @Provides
    fun provideProxyChainDao(db: AppDatabase): ProxyChainDao = db.proxyChainDao()

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient {
        val urlRedactor = Regex("""(https?://[^/\s]+)([^\s]*)""")
        val logging = HttpLoggingInterceptor { msg ->
            val sanitized = urlRedactor.replace(msg) { m -> "${m.groupValues[1]}/<redacted>" }
            android.util.Log.d("VelaHttp", sanitized)
        }.apply {
            redactHeader("Authorization")
            redactHeader("Cookie")
            level = if (BuildConfig.DEBUG) {
                HttpLoggingInterceptor.Level.BASIC
            } else {
                HttpLoggingInterceptor.Level.NONE
            }
        }
        return OkHttpClient.Builder()
            .addInterceptor(logging)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
}
