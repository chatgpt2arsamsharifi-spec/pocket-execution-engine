package com.pocketexecutionengine.app

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class GitHubActionsClientTest {
    private class FakeTransport(var response: GitHubHttpResponse) : GitHubHttpTransport {
        var method: String? = null
        var path: String? = null
        var body: String? = null
        override fun execute(method: String, path: String, body: String?): GitHubHttpResponse {
            this.method = method
            this.path = path
            this.body = body
            return response
        }
    }

    @Test
    fun listsAccessibleRepositoriesWithPrivateVisibilityIncluded() {
        val transport = FakeTransport(
            GitHubHttpResponse(
                200,
                """[{"full_name":"owner/private-app","private":true,"default_branch":"main"},{"full_name":"owner/public-app","private":false,"default_branch":"trunk"}]"""
            )
        )
        val repositories = GitHubActionsClient({ "token" }, transport).listAccessibleRepositories()

        assertEquals("GET", transport.method)
        assertTrue(transport.path!!.contains("visibility=all"))
        assertTrue(transport.path!!.contains("page=1"))
        assertEquals(2, repositories.size)
        assertEquals("owner/private-app", repositories[0].fullName)
        assertTrue(repositories[0].isPrivate)
        assertEquals("trunk", repositories[1].defaultBranch)
    }

    @Test
    fun listsBranchesAndCommitShas() {
        val transport = FakeTransport(
            GitHubHttpResponse(
                200,
                """[{"name":"main","commit":{"sha":"abc123"}},{"name":"feature/android","commit":{"sha":"def456"}}]"""
            )
        )
        val branches = GitHubActionsClient({ "token" }, transport).listBranches("owner/project")

        assertEquals("/repos/owner/project/branches?per_page=100&page=1", transport.path)
        assertEquals(2, branches.size)
        assertEquals("feature/android", branches[1].name)
        assertEquals("def456", branches[1].commitSha)
    }


    @Test
    fun paginatesRepositoryAndBranchDiscoveryUntilTheFinalShortPage() {
        val repositoryPageOne = (1..100).joinToString(prefix = "[", postfix = "]") { index ->
            """{"full_name":"owner/repo$index","private":false,"default_branch":"main"}"""
        }
        val repositoryPaths = mutableListOf<String>()
        val repositoryResponses = ArrayDeque(listOf(
            GitHubHttpResponse(200, repositoryPageOne),
            GitHubHttpResponse(200, """[{"full_name":"owner/repo101","private":true,"default_branch":"trunk"}]""")
        ))
        val repositoryTransport = object : GitHubHttpTransport {
            override fun execute(method: String, path: String, body: String?): GitHubHttpResponse {
                repositoryPaths += path
                return repositoryResponses.removeFirst()
            }
        }
        val repositories = GitHubActionsClient({ "token" }, repositoryTransport).listAccessibleRepositories()
        assertEquals(101, repositories.size)
        assertEquals("owner/repo101", repositories.last().fullName)
        assertTrue(repositoryPaths[0].endsWith("per_page=100&page=1"))
        assertTrue(repositoryPaths[1].endsWith("per_page=100&page=2"))

        val branchPageOne = (1..100).joinToString(prefix = "[", postfix = "]") { index ->
            """{"name":"branch$index","commit":{"sha":"sha$index"}}"""
        }
        val branchPaths = mutableListOf<String>()
        val branchResponses = ArrayDeque(listOf(
            GitHubHttpResponse(200, branchPageOne),
            GitHubHttpResponse(200, """[{"name":"branch101","commit":{"sha":"sha101"}}]""")
        ))
        val branchTransport = object : GitHubHttpTransport {
            override fun execute(method: String, path: String, body: String?): GitHubHttpResponse {
                branchPaths += path
                return branchResponses.removeFirst()
            }
        }
        val branches = GitHubActionsClient({ "token" }, branchTransport).listBranches("owner/project")
        assertEquals(101, branches.size)
        assertEquals("branch101", branches.last().name)
        assertTrue(branchPaths[0].endsWith("per_page=100&page=1"))
        assertTrue(branchPaths[1].endsWith("per_page=100&page=2"))
    }

    @Test
    fun dispatchUsesOnlyAllowlistedOperationAndWorkflowDispatchEndpoint() {
        val transport = FakeTransport(GitHubHttpResponse(204, ""))
        val client = GitHubActionsClient({ "test-token" }, transport)
        val receipt = client.dispatchBuild("owner/project", "feature/android", BuildOperation.BUILD_AND_TEST)

        assertEquals("POST", transport.method)
        assertEquals("/repos/owner/project/actions/workflows/android-ci.yml/dispatches", transport.path)
        val inputs = JSONObject(transport.body!!).getJSONObject("inputs")
        assertEquals("feature/android", JSONObject(transport.body!!).getString("ref"))
        assertEquals("build_and_test", inputs.getString("operation"))
        assertEquals(receipt.requestId, inputs.getString("request_id"))
        assertEquals("owner/project", receipt.repository)
    }

    @Test
    fun findsRunUsingUniqueRequestIdRatherThanOnlyTimestamp() {
        val transport = FakeTransport(GitHubHttpResponse(200, ""))
        val client = GitHubActionsClient({ "test-token" }, transport)
        val receipt = WorkflowDispatchReceipt(
            acceptedAt = java.time.Instant.parse("2026-12-10T10:01:00Z"),
            repository = "owner/project",
            branch = "feature/android",
            operation = BuildOperation.BUILD_APK,
            requestId = "request-123"
        )
        transport.response = GitHubHttpResponse(200, """{"workflow_runs":[
            {"id":11,"name":"Android CI","display_title":"PEE request-123 · build_apk","status":"queued","conclusion":null,"head_branch":"feature/android","head_sha":"bbb","html_url":"https://example.test/11","created_at":"2026-12-10T09:00:00Z","event":"workflow_dispatch"},
            {"id":12,"name":"Android CI","display_title":"PEE unrelated · build_apk","status":"completed","conclusion":"success","head_branch":"feature/android","head_sha":"ccc","html_url":"https://example.test/12","created_at":"2026-12-10T10:02:00Z","event":"workflow_dispatch"}
        ]}""")

        val run = client.findDispatchedRun(receipt)

        assertNotNull(run)
        assertEquals(11L, run!!.id)
        assertEquals("bbb", run.headSha)
        assertTrue(transport.path!!.contains("event=workflow_dispatch"))
    }

    @Test
    fun parsesJobsAndSteps() {
        val transport = FakeTransport(GitHubHttpResponse(200, """{"jobs":[{"id":42,"name":"build","status":"completed","conclusion":"success","steps":[{"name":"Checkout","status":"completed","conclusion":"success"}]}]}"""))
        val jobs = GitHubActionsClient({ "token" }, transport).getRunJobs("owner/project", 7)
        assertEquals(1, jobs.size)
        assertEquals(42L, jobs[0].id)
        assertEquals("Checkout", jobs[0].steps[0].name)
        assertEquals("success", jobs[0].steps[0].conclusion)
    }

    @Test
    fun paginatesWorkflowJobsBeyondFirstHundred() {
        val firstPage = (1..100).joinToString(prefix = "[", postfix = "]") { index ->
            """{"id":$index,"name":"job$index","status":"completed","conclusion":"success","steps":[]}"""
        }
        val paths = mutableListOf<String>()
        val responses = ArrayDeque(listOf(
            GitHubHttpResponse(200, """{"total_count":101,"jobs":$firstPage}"""),
            GitHubHttpResponse(200, """{"total_count":101,"jobs":[{"id":101,"name":"job101","status":"completed","conclusion":"success","steps":[]}]}""")
        ))
        val transport = object : GitHubHttpTransport {
            override fun execute(method: String, path: String, body: String?): GitHubHttpResponse {
                paths += path
                return responses.removeFirst()
            }
        }

        val jobs = GitHubActionsClient({ "token" }, transport).getRunJobs("owner/project", 7)

        assertEquals(101, jobs.size)
        assertEquals(101L, jobs.last().id)
        assertTrue(paths[0].endsWith("jobs?per_page=100&page=1"))
        assertTrue(paths[1].endsWith("jobs?per_page=100&page=2"))
    }

    @Test
    fun paginatesWorkflowArtifactsBeyondFirstHundred() {
        val firstPage = (1..100).joinToString(prefix = "[", postfix = "]") { index ->
            """{"id":$index,"name":"artifact$index","size_in_bytes":10,"expired":false,"archive_download_url":"https://example.test/$index"}"""
        }
        val paths = mutableListOf<String>()
        val responses = ArrayDeque(listOf(
            GitHubHttpResponse(200, """{"total_count":101,"artifacts":$firstPage}"""),
            GitHubHttpResponse(200, """{"total_count":101,"artifacts":[{"id":101,"name":"artifact101","size_in_bytes":11,"expired":false,"archive_download_url":"https://example.test/101"}]}""")
        ))
        val transport = object : GitHubHttpTransport {
            override fun execute(method: String, path: String, body: String?): GitHubHttpResponse {
                paths += path
                return responses.removeFirst()
            }
        }

        val artifacts = GitHubActionsClient({ "token" }, transport).getRunArtifacts("owner/project", 7)

        assertEquals(101, artifacts.size)
        assertEquals(101L, artifacts.last().id)
        assertTrue(paths[0].endsWith("artifacts?per_page=100&page=1"))
        assertTrue(paths[1].endsWith("artifacts?per_page=100&page=2"))
    }

    @Test
    fun rejectsInvalidRepositoryBeforeNetworkCall() {
        val transport = FakeTransport(GitHubHttpResponse(204, ""))
        try {
            GitHubActionsClient({ "token" }, transport).getRunJobs("../owner/project", 7)
            fail("Expected invalid repository to be rejected")
        } catch (expected: IllegalArgumentException) {
            assertNull(transport.path)
        }
    }

    @Test
    fun reportsHttpFailuresWithStatusCode() {
        val transport = FakeTransport(GitHubHttpResponse(403, "forbidden"))
        try {
            GitHubActionsClient({ "token" }, transport).getRun("owner/project", 9)
            fail("Expected API exception")
        } catch (expected: GitHubApiException) {
            assertEquals(403, expected.statusCode)
            assertTrue(expected.message!!.contains("HTTP 403"))
        }
    }
}
