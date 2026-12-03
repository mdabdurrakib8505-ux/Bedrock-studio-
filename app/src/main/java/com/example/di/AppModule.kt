package com.example.di

import android.content.Context
import androidx.room.Room
import com.example.core.database.AiMessageDao
import com.example.core.database.FilePinDao
import com.example.core.database.ProjectDao
import com.example.core.database.ProviderProfileDao
import com.example.core.database.SnapshotDao
import com.example.core.database.StudioDatabase
import com.example.core.security.SecretStore
import com.example.data.github.GitHubActionsApi
import com.example.data.github.GitHubApi
import com.example.data.github.GitHubOAuthApi
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    @Provides
    @Singleton
    fun provideMoshi(): Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    @Provides
    @Singleton
    fun provideStudioDatabase(@ApplicationContext context: Context): StudioDatabase =
        Room.databaseBuilder(context, StudioDatabase::class.java, "bedrock_studio.db")
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()

    @Provides fun provideProjectDao(db: StudioDatabase): ProjectDao = db.projectDao()
    @Provides fun provideSnapshotDao(db: StudioDatabase): SnapshotDao = db.snapshotDao()
    @Provides fun provideAiMessageDao(db: StudioDatabase): AiMessageDao = db.aiMessageDao()
    @Provides fun provideProviderProfileDao(db: StudioDatabase): ProviderProfileDao = db.providerProfileDao()
    @Provides fun provideFilePinDao(db: StudioDatabase): FilePinDao = db.filePinDao()
    @Provides fun provideBookmarkDao(db: StudioDatabase): com.example.core.database.BookmarkDao = db.bookmarkDao()

    @Provides
    @Singleton
    fun provideBaseOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    @Provides
    @Singleton
    @Named("github")
    fun provideGitHubOkHttpClient(
        base: OkHttpClient,
        secretStore: SecretStore
    ): OkHttpClient = base.newBuilder()
        .addInterceptor { chain ->
            val token = secretStore.getGitHubToken()
            val req = chain.request().newBuilder()
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .apply {
                    if (!token.isNullOrBlank()) {
                        header("Authorization", "Bearer $token")
                    }
                }
                .build()
            chain.proceed(req)
        }
        .build()

    @Provides
    @Singleton
    @Named("github")
    fun provideGitHubRetrofit(
        @Named("github") client: OkHttpClient,
        moshi: Moshi
    ): Retrofit = Retrofit.Builder()
        .baseUrl("https://api.github.com/")
        .client(client)
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .build()

    @Provides
    @Singleton
    fun provideGitHubApi(@Named("github") retrofit: Retrofit): GitHubApi =
        retrofit.create(GitHubApi::class.java)

    @Provides
    @Singleton
    fun provideGitHubActionsApi(@Named("github") retrofit: Retrofit): GitHubActionsApi =
        retrofit.create(GitHubActionsApi::class.java)

    @Provides
    @Singleton
    fun provideGitHubOAuthApi(client: OkHttpClient, moshi: Moshi): GitHubOAuthApi =
        Retrofit.Builder()
            .baseUrl("https://github.com/")
            .client(client)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(GitHubOAuthApi::class.java)
}
