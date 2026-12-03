package com.example.data.github

import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.Field
import retrofit2.http.FormUrlEncoded
import retrofit2.http.GET
import retrofit2.http.Headers
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming

interface GitHubApi {
    @GET("user")
    suspend fun currentUser(): GhUser

    @GET("user/repos")
    suspend fun repos(
        @Query("sort") sort: String = "updated",
        @Query("per_page") perPage: Int = 100
    ): List<GhRepo>

    @POST("user/repos")
    suspend fun createRepo(@Body body: CreateRepoRequest): GhRepo

    @GET("repos/{owner}/{repo}/branches")
    suspend fun branches(
        @Path("owner") owner: String,
        @Path("repo") repo: String
    ): List<GhBranch>

    @GET("repos/{owner}/{repo}/commits")
    suspend fun commits(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Query("sha") branch: String,
        @Query("per_page") perPage: Int = 30
    ): List<GhCommitListItem>

    @GET("repos/{owner}/{repo}/commits/{sha}")
    suspend fun commitDetail(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("sha") sha: String
    ): GhCommitDetail

    @GET("repos/{owner}/{repo}/zipball/{ref}")
    @Streaming
    suspend fun zipball(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("ref") ref: String
    ): ResponseBody

    @GET("repos/{owner}/{repo}/git/ref/heads/{branch}")
    suspend fun getRef(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("branch") branch: String
    ): GhRefResponse

    @POST("repos/{owner}/{repo}/git/refs")
    suspend fun createRef(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Body body: GhCreateRefRequest
    ): GhRefResponse

    @GET("repos/{owner}/{repo}/git/commits/{sha}")
    suspend fun getGitCommit(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("sha") sha: String
    ): GhCommitDataResponse

    @GET("repos/{owner}/{repo}/git/trees/{sha}")
    suspend fun getTree(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("sha") sha: String,
        @Query("recursive") recursive: Int = 1
    ): GhTreeResponse

    @POST("repos/{owner}/{repo}/git/blobs")
    suspend fun createBlob(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Body body: GhBlobRequest
    ): GhShaResponse

    @POST("repos/{owner}/{repo}/git/trees")
    suspend fun createTree(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Body body: GhTreeRequest
    ): GhShaResponse

    @POST("repos/{owner}/{repo}/git/commits")
    suspend fun createCommit(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Body body: GhCreateCommitRequest
    ): GhShaResponse

    @PATCH("repos/{owner}/{repo}/git/refs/heads/{branch}")
    suspend fun updateRef(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("branch") branch: String,
        @Body body: GhUpdateRefRequest
    ): GhRefResponse

    @Headers("Accept: application/vnd.github.raw+json")
    @GET("repos/{owner}/{repo}/contents/{path}")
    suspend fun rawFileContent(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("path", encoded = true) path: String,
        @Query("ref") ref: String
    ): ResponseBody
}

interface GitHubActionsApi {
    @POST("repos/{owner}/{repo}/actions/workflows/{file}/dispatches")
    suspend fun dispatch(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("file") workflowFile: String,
        @Body body: GhDispatchRequest
    ): Response<Unit>

    @GET("repos/{owner}/{repo}/actions/runs")
    suspend fun runs(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Query("branch") branch: String,
        @Query("per_page") perPage: Int = 15
    ): GhWorkflowRunsResponse

    @GET("repos/{owner}/{repo}/actions/runs/{runId}/artifacts")
    suspend fun artifacts(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("runId") runId: Long
    ): GhArtifactsResponse

    @GET("repos/{owner}/{repo}/actions/artifacts/{id}/zip")
    @Streaming
    suspend fun downloadArtifact(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("id") id: Long
    ): ResponseBody

    @GET("repos/{owner}/{repo}/actions/runs/{runId}/logs")
    @Streaming
    suspend fun runLogs(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Path("runId") runId: Long
    ): ResponseBody
}

interface GitHubOAuthApi {
    @FormUrlEncoded
    @Headers("Accept: application/json")
    @POST("login/device/code")
    suspend fun requestDeviceCode(
        @Field("client_id") clientId: String,
        @Field("scope") scope: String = "repo workflow"
    ): GhDeviceCodeResponse

    @FormUrlEncoded
    @Headers("Accept: application/json")
    @POST("login/oauth/access_token")
    suspend fun pollAccessToken(
        @Field("client_id") clientId: String,
        @Field("device_code") deviceCode: String,
        @Field("grant_type") grantType: String = "urn:ietf:params:oauth:grant-type:device_code"
    ): GhOAuthTokenResponse
}
