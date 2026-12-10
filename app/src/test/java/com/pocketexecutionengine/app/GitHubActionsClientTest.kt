package com.pocketexecutionengine.app

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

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
    fun dispatchUsesOnlyAllowlistedOperationAndWorkflowDispatchEndpoint() {
        val transport = FakeTransport(GitHubHttpResponse(204, ""))
        val client = GitHubActionsClient({ "test-token" }, transport)

        val receipt = client.dispatchBuild(
            repository = "owner/project",
            branch = "feature/android",
            operation = BuildOperation.BUILD_AND_TEST
        )

        assertEquals("POST", transport.method)
        assertEquals(
            "/repos/owner/project/actions/workflows/android-ci.yml/dispatches",
            transport.path
        )
        assertTrue(transport.body!!.contains("\"ref\":\"feature/android\""))
        assertTrue(transport.body!!.contains("\"operation\":\"build_and_test\""))
        assertEquals("owner/project", receipt.repository)
        assertEquals("feature/android", receipt.branch)
    }

    @Test
    fun findsOnlyMatchingWorkflowDispatchRunAfterReceiptTime() {
        val transport = FakeTransport(
            GitHubHttpResponse(
                200,
                """{"workflow_runs":[
                    {"id":10,"name":"Android CI","status":"completed","conclusion":"success","head_branch":"main","head_sha":"aaa","html_url":"https://example.test/10","created_at":"2026-12-10T10:00:00Z","event":"workflow_dispatch"},
                    {"id":11,"name":"Android CI","status":"queued","conclusion":null,"head_branch":"feature/android","head_sha":"bbb","html_url":"https://example.test/11","created_at":"2026-12-10T10:02:00Z","event":"workflow_dispatch"},
                    {"id":12,"name":"Android CI","status":"completed","conclusion":"success","head_branch":"feature/android","head_sha":"ccc","html_url":"https://example.test/12","created_at":"2026-12-10T09:00:00Z","event":"workflow_dispatch"}
                ]}"""
            )
        )
        val client = GitHubActionsClient({ "test-token" }, transport)
        val receipt = WorkflowDispatchReceipt(
            acceptedAt = Instant.parse("2026-12-10T10:01:00Z"),
            repository = "owner/project",
            branch = "feature/android",
            operation = BuildOperation.BUILD_APK
        )

        val run = client.findDispatchedRun(receipt)

        assertNotNull(run)
        assertEquals(11L, run!!.id)
        assertEquals("bbb", run.headSha)
        assertTrue(transport.path!!.contains("event=workflow_dispatch"))
    }

    @Test
    fun parsesJobsAndSteps() {
        val transport = FakeTransport(
            GitHubHttpResponse(
                200,
                """{"jobs":[{"id":42,"name":"build","status":"completed","conclusion":"success",
                    "steps":[{"name":"Checkout","status":"completed","conclusion":"success"}]}]}"""
            )
        )
        val jobs = GitHubActionsClient({ "token" }, transport).getRunJobs("owner/project", 7)

        assertEquals(1, jobs.size)
        assertEquals(42L, jobs[0].id)
        assertEquals("Checkout", jobs[0].steps[0].name)
        assertEquals("success", jobs[0].steps[0].conclusion)
    }

    @Test
    fun rejectsInvalidRepositoryBeforeNetworkCall() {
        val transport = FakeTransport(GitHubHttpResponse(204, ""))
        val client = GitHubActionsClient({ "token" }, transport)

        try {
            client.getRunJobs("../owner/project", 7)
            fail("Expected invalid repository to be rejected")
        } catch (expected: IllegalArgumentException) {
            assertNull(transport.path)
        }
    }

    @Test
    fun reportsHttpFailuresWithStatusCode() {
        val transport = FakeTransport(GitHubHttpResponse(403, "forbidden"))
        val client = GitHubActionsClient({ "token" }, transport)

        try {
            client.getRun("owner/project", 9)
            fail("Expected API exception")
        } catch (expected: GitHubApiException) {
            assertEquals(403, expected.statusCode)
            assertTrue(expected.message!!.contains("HTTP 403"))
        }
    }
}
