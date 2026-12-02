package com.example.data.github

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class GhUser(
    val login: String,
    val name: String? = null,
    @Json(name = "avatar_url") val avatarUrl: String? = null
)

@JsonClass(generateAdapter = true)
data class GhOwner(
    val login: String
)

@JsonClass(generateAdapter = true)
data class GhRepo(
    val id: Long,
    val name: String,
    @Json(name = "full_name") val fullName: String,
    val owner: GhOwner,
    @Json(name = "default_branch") val defaultBranch: String = "main",
    @Json(name = "private") val isPrivate: Boolean = false,
    val description: String? = null
)

@JsonClass(generateAdapter = true)
data class CreateRepoRequest(
    val name: String,
    val description: String = "",
    @Json(name = "private") val isPrivate: Boolean = false,
    @Json(name = "auto_init") val autoInit: Boolean = true
)

@JsonClass(generateAdapter = true)
data class GhBranchCommit(val sha: String)

@JsonClass(generateAdapter = true)
data class GhBranch(
    val name: String,
    val commit: GhBranchCommit
)

@JsonClass(generateAdapter = true)
data class GhCommitAuthor(
    val name: String = "",
    val date: String = ""
)

@JsonClass(generateAdapter = true)
data class GhCommitInner(
    val message: String = "",
    val author: GhCommitAuthor? = null
)

@JsonClass(generateAdapter = true)
data class GhCommitListItem(
    val sha: String,
    val commit: GhCommitInner
)

@JsonClass(generateAdapter = true)
data class GhCommitFile(
    val filename: String,
    val status: String,
    val additions: Int = 0,
    val deletions: Int = 0,
    val patch: String? = null
)

@JsonClass(generateAdapter = true)
data class GhCommitDetail(
    val sha: String,
    val commit: GhCommitInner,
    val files: List<GhCommitFile> = emptyList()
)

@JsonClass(generateAdapter = true)
data class GhRefObject(val sha: String)

@JsonClass(generateAdapter = true)
data class GhRefResponse(
    val ref: String,
    @Json(name = "object") val obj: GhRefObject
)

@JsonClass(generateAdapter = true)
data class GhCreateRefRequest(
    val ref: String,
    val sha: String
)

@JsonClass(generateAdapter = true)
data class GhTreeRef(val sha: String)

@JsonClass(generateAdapter = true)
data class GhCommitDataResponse(
    val sha: String,
    val tree: GhTreeRef
)

@JsonClass(generateAdapter = true)
data class GhTreeEntry(
    val path: String,
    val mode: String = "100644",
    val type: String = "blob",
    val sha: String? = null
)

@JsonClass(generateAdapter = true)
data class GhTreeResponse(
    val sha: String,
    val tree: List<GhTreeEntry> = emptyList(),
    val truncated: Boolean = false
)

@JsonClass(generateAdapter = true)
data class GhBlobRequest(
    val content: String,
    val encoding: String = "base64"
)

@JsonClass(generateAdapter = true)
data class GhShaResponse(val sha: String)

@JsonClass(generateAdapter = true)
data class GhTreeRequest(
    @Json(name = "base_tree") val baseTree: String? = null,
    val tree: List<GhTreeEntry>
)

@JsonClass(generateAdapter = true)
data class GhCreateCommitRequest(
    val message: String,
    val tree: String,
    val parents: List<String>
)

@JsonClass(generateAdapter = true)
data class GhUpdateRefRequest(
    val sha: String,
    val force: Boolean = false
)

@JsonClass(generateAdapter = true)
data class GhDispatchRequest(val ref: String)

@JsonClass(generateAdapter = true)
data class GhWorkflowRun(
    val id: Long,
    @Json(name = "run_number") val runNumber: Int,
    val status: String,
    val conclusion: String? = null,
    @Json(name = "head_branch") val headBranch: String = "",
    @Json(name = "head_sha") val headSha: String = "",
    @Json(name = "created_at") val createdAt: String = "",
    @Json(name = "updated_at") val updatedAt: String = ""
)

@JsonClass(generateAdapter = true)
data class GhWorkflowRunsResponse(
    @Json(name = "workflow_runs") val workflowRuns: List<GhWorkflowRun> = emptyList()
)

@JsonClass(generateAdapter = true)
data class GhArtifact(
    val id: Long,
    val name: String,
    @Json(name = "size_in_bytes") val sizeInBytes: Long = 0L,
    val expired: Boolean = false
)

@JsonClass(generateAdapter = true)
data class GhArtifactsResponse(
    val artifacts: List<GhArtifact> = emptyList()
)

@JsonClass(generateAdapter = true)
data class GhDeviceCodeResponse(
    @Json(name = "device_code") val deviceCode: String,
    @Json(name = "user_code") val userCode: String,
    @Json(name = "verification_uri") val verificationUri: String,
    @Json(name = "expires_in") val expiresIn: Int = 900,
    val interval: Int = 5
)

@JsonClass(generateAdapter = true)
data class GhOAuthTokenResponse(
    @Json(name = "access_token") val accessToken: String? = null,
    val error: String? = null
)
