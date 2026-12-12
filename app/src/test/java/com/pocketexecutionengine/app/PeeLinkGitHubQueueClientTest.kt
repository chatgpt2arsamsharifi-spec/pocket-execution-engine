package com.pocketexecutionengine.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.util.Collections
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PeeLinkGitHubQueueClientTest {
    private class FakeLedger : PeeLinkTaskLedger {
        val states = mutableMapOf<String, String>()
        val results = mutableMapOf<String, PeeLinkResult>()
        override fun isCompleted(idempotencyKey: String) = states[idempotencyKey] == "completed"
        override fun isClaimed(idempotencyKey: String) = states[idempotencyKey] == "claimed"
        override fun recordClaimed(idempotencyKey: String) { if (!isCompleted(idempotencyKey)) states[idempotencyKey] = "claimed" }
        override fun recordCompleted(idempotencyKey: String) { states[idempotencyKey] = "completed" }
        override fun cachedResult(idempotencyKey: String) = results[idempotencyKey]
        override fun cacheResult(idempotencyKey: String, result: PeeLinkResult) { results[idempotencyKey] = result }
        val attempts = mutableMapOf<String, Int>()
        override fun clearCachedResult(idempotencyKey: String) { results.remove(idempotencyKey) }
        override fun executionAttempts(idempotencyKey: String) = attempts[idempotencyKey] ?: 0
        override fun recordExecutionAttempt(idempotencyKey: String) {
            attempts[idempotencyKey] = executionAttempts(idempotencyKey) + 1
        }
        val retryTimes = mutableMapOf<String, Instant>()
        override fun retryAt(idempotencyKey: String) = retryTimes[idempotencyKey]
        override fun setRetryAt(idempotencyKey: String, instant: Instant) { retryTimes[idempotencyKey] = instant }
        override fun clearRetryAt(idempotencyKey: String) { retryTimes.remove(idempotencyKey) }
        val inProgress = mutableSetOf<String>()
        override fun isExecutionInProgress(idempotencyKey: String) = idempotencyKey in inProgress
        override fun markExecutionStarted(idempotencyKey: String) { inProgress.add(idempotencyKey) }
        override fun clearExecutionStarted(idempotencyKey: String) { inProgress.remove(idempotencyKey) }
        val remoteClaims = mutableSetOf<String>()
        override fun isClaimedByAnotherDevice(taskId: String) = taskId in remoteClaims
        override fun recordClaimedByAnotherDevice(taskId: String) { remoteClaims.add(taskId) }
        val approvedReruns = mutableSetOf<String>()
        private fun approvalKey(idempotencyKey: String, taskId: String) = "$idempotencyKey|$taskId"
        override fun hasPendingApprovedRerun(idempotencyKey: String, taskId: String) = approvalKey(idempotencyKey, taskId) in approvedReruns
        override fun markPendingApprovedRerun(idempotencyKey: String, taskId: String) { approvedReruns.add(approvalKey(idempotencyKey, taskId)) }
        override fun clearPendingApprovedRerun(idempotencyKey: String, taskId: String) { approvedReruns.remove(approvalKey(idempotencyKey, taskId)) }
    }

    private class FakeTransport(
        private val handler: (String, String, String?) -> GitHubHttpResponse
    ) : GitHubHttpTransport {
        val calls = Collections.synchronizedList(mutableListOf<Triple<String, String, String?>>())
        override fun execute(method: String, path: String, body: String?): GitHubHttpResponse {
            calls += Triple(method, path, body)
            return handler(method, path, body)
        }
    }

    private val now = Instant.parse("2026-12-11T12:00:00Z")

    private fun task(
        id: String = "task-00000001",
        key: String = "idem-00000001",
        expiry: Instant = now.plusSeconds(600)
    ) = PeeLinkTask(
        protocolVersion = "1.0",
        taskId = id,
        idempotencyKey = key,
        createdAt = now.minusSeconds(30),
        expiresAt = expiry,
        operationType = "run_python",
        projectReference = JSONObject().put("workspace", "default"),
        inputManifest = JSONObject(),
        executionSteps = org.json.JSONArray(),
        requestedTests = org.json.JSONArray(),
        outputRequirements = JSONObject(),
        permissionManifest = JSONObject(),
        retryPolicy = JSONObject()
    )

    private fun result(id: String = "task-00000001") = PeeLinkResult(
        taskId = id,
        status = PeeLinkStatus.COMPLETED,
        startedAt = now,
        completedAt = now.plusSeconds(2),
        executionDurationMs = 2000,
        exitCode = 0,
        structuredLogs = org.json.JSONArray(),
        errors = org.json.JSONArray(),
        testResults = org.json.JSONArray(),
        changedFiles = org.json.JSONArray(),
        artifactManifest = org.json.JSONArray(),
        retryable = false
    )

    private fun approvalTask() = task().copy(
        executionSteps = org.json.JSONArray().put(
            JSONObject().put("type", "run_python").put("source", "print('approved')")
        ),
        permissionManifest = JSONObject().put("allow_python_execution", true)
    )

    private fun needsApprovalResult() = PeeLinkResult(
        taskId = "task-00000001",
        status = PeeLinkStatus.NEEDS_APPROVAL,
        startedAt = null,
        completedAt = now,
        executionDurationMs = null,
        exitCode = null,
        structuredLogs = org.json.JSONArray(),
        errors = org.json.JSONArray(),
        testResults = org.json.JSONArray(),
        changedFiles = org.json.JSONArray(),
        artifactManifest = org.json.JSONArray(),
        retryable = false
    )

    private fun contentResponse(value: String, sha: String = "blob-sha") =
        GitHubHttpResponse(200, JSONObject()
            .put("encoding", "base64")
            .put("content", Base64Wire.encode(value.toByteArray(Charsets.UTF_8)))
            .put("sha", sha)
            .toString())

    @Test
    fun readsOnlyMatchingExplicitCancellationControlMarker() {
        val control = JSONObject().put("protocol_version", "1.0").put("task_id", "task-00000001").put("action", "cancel")
        val transport = FakeTransport { method, path, _ ->
            assertEquals("GET", method)
            assertTrue(path.endsWith("/bridge/v1/control/task-00000001.json?ref=main"))
            contentResponse(control.toString())
        }
        val client = PeeLinkGitHubQueueClient("owner/project", "main", { "token" }, transport, FakeLedger(), { now })
        assertTrue(client.isCancellationRequested("task-00000001"))
    }

    @Test
    fun missingCancellationControlMeansContinue() {
        val transport = FakeTransport { _, _, _ -> GitHubHttpResponse(404, "not found") }
        val client = PeeLinkGitHubQueueClient("owner/project", "main", { "token" }, transport, FakeLedger(), { now })
        assertFalse(client.isCancellationRequested("task-00000001"))
    }

    @Test
    fun rejectsCancellationMarkerForDifferentTask() {
        val control = JSONObject().put("protocol_version", "1.0").put("task_id", "task-00000002").put("action", "cancel")
        val transport = FakeTransport { _, _, _ -> contentResponse(control.toString()) }
        val client = PeeLinkGitHubQueueClient("owner/project", "main", { "token" }, transport, FakeLedger(), { now })
        assertThrows(IllegalArgumentException::class.java) { client.isCancellationRequested("task-00000001") }
    }
    @Test
    fun persistsExecutionJournalUntilOutcomeIsDurablyCached() {
        val ledger = FakeLedger()
        ledger.markExecutionStarted("idem-00000001")
        assertTrue(ledger.isExecutionInProgress("idem-00000001"))
        ledger.cacheResult("idem-00000001", result())
        ledger.clearExecutionStarted("idem-00000001")
        assertFalse(ledger.isExecutionInProgress("idem-00000001"))
        assertEquals(PeeLinkStatus.COMPLETED, ledger.cachedResult("idem-00000001")?.status)
    }

    @Test
    fun listsAndValidatesInboxTasks() {
        val expected = task()
        val transport = FakeTransport { method, path, _ ->
            when {
                path.endsWith("/git/ref/heads/main") ->
                    GitHubHttpResponse(200, """{"object":{"sha":"commit-sha"}}""")
                path.endsWith("/git/commits/commit-sha") ->
                    GitHubHttpResponse(200, """{"tree":{"sha":"root-tree"}}""")
                path.endsWith("/git/trees/root-tree") ->
                    GitHubHttpResponse(200, """{"truncated":false,"tree":[{"path":"bridge","type":"tree","sha":"bridge-tree"}]}""")
                path.endsWith("/git/trees/bridge-tree") ->
                    GitHubHttpResponse(200, """{"truncated":false,"tree":[{"path":"v1","type":"tree","sha":"v1-tree"}]}""")
                path.endsWith("/git/trees/v1-tree") ->
                    GitHubHttpResponse(200, """{"truncated":false,"tree":[{"path":"inbox","type":"tree","sha":"inbox-tree"}]}""")
                path.endsWith("/git/trees/inbox-tree") ->
                    GitHubHttpResponse(200, """{"truncated":false,"tree":[{"path":"task-00000001.json","type":"blob","sha":"task-blob"}]}""")
                method == "GET" && path.contains("/inbox/task-00000001.json?") ->
                    contentResponse(expected.toJson().toString())
                else -> GitHubHttpResponse(500, "unexpected $method $path")
            }
        }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )

        val tasks = client.listInboxTasks()

        assertEquals(1, tasks.size)
        assertEquals(expected.taskId, tasks.single().taskId)
        assertTrue(transport.calls.first().second.endsWith("/git/ref/heads/main"))
    }



    @Test
    fun listsInboxBeyondContentsApiThousandEntryLimit() {
        val expected = task()
        val entries = (1..1005).joinToString(",") { index ->
            """{"path":"task-${index.toString().padStart(8, '0')}.json","type":"blob","sha":"blob-${index}"}"""
        }
        val transport = FakeTransport { method, path, _ ->
            when {
                path.endsWith("/git/ref/heads/main") ->
                    GitHubHttpResponse(200, """{"object":{"sha":"commit-sha"}}""")
                path.endsWith("/git/commits/commit-sha") ->
                    GitHubHttpResponse(200, """{"tree":{"sha":"root-tree"}}""")
                path.endsWith("/git/trees/root-tree") ->
                    GitHubHttpResponse(200, """{"truncated":false,"tree":[{"path":"bridge","type":"tree","sha":"bridge-tree"}]}""")
                path.endsWith("/git/trees/bridge-tree") ->
                    GitHubHttpResponse(200, """{"truncated":false,"tree":[{"path":"v1","type":"tree","sha":"v1-tree"}]}""")
                path.endsWith("/git/trees/v1-tree") ->
                    GitHubHttpResponse(200, """{"truncated":false,"tree":[{"path":"inbox","type":"tree","sha":"inbox-tree"}]}""")
                path.endsWith("/git/trees/inbox-tree") ->
                    GitHubHttpResponse(200, """{"truncated":false,"tree":[$entries]}""")
                path.contains("/inbox/task-00000001.json?") ->
                    contentResponse(expected.toJson().toString())
                path.contains("/inbox/") -> GitHubHttpResponse(404, "missing")
                else -> GitHubHttpResponse(500, "unexpected $method $path")
            }
        }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )

        val tasks = client.listInboxTasks()

        assertEquals(listOf(expected.taskId), tasks.map { it.taskId })
        assertTrue(transport.calls.any { it.second.endsWith("/git/trees/inbox-tree") })
        assertEquals(1005, transport.calls.count { it.first == "GET" && it.second.contains("/inbox/") })
    }

    @Test
    fun rejectsEveryInboxTaskThatReusesAnIdempotencyKey() {
        val first = task(id = "task-00000001", key = "idem-shared-001")
        val second = task(id = "task-00000002", key = "idem-shared-001")
        val rejected = mutableListOf<String>()
        val transport = FakeTransport { method, path, _ ->
            when {
                path.endsWith("/git/ref/heads/main") ->
                    GitHubHttpResponse(200, """{"object":{"sha":"commit-sha"}}""")
                path.endsWith("/git/commits/commit-sha") ->
                    GitHubHttpResponse(200, """{"tree":{"sha":"root-tree"}}""")
                path.endsWith("/git/trees/root-tree") ->
                    GitHubHttpResponse(200, """{"truncated":false,"tree":[{"path":"bridge","type":"tree","sha":"bridge-tree"}]}""")
                path.endsWith("/git/trees/bridge-tree") ->
                    GitHubHttpResponse(200, """{"truncated":false,"tree":[{"path":"v1","type":"tree","sha":"v1-tree"}]}""")
                path.endsWith("/git/trees/v1-tree") ->
                    GitHubHttpResponse(200, """{"truncated":false,"tree":[{"path":"inbox","type":"tree","sha":"inbox-tree"}]}""")
                path.endsWith("/git/trees/inbox-tree") ->
                    GitHubHttpResponse(200, """{"truncated":false,"tree":[
                        {"path":"task-00000001.json","type":"blob","sha":"one"},
                        {"path":"task-00000002.json","type":"blob","sha":"two"}
                    ]}""")
                method == "GET" && path.contains("/inbox/task-00000001.json?") ->
                    contentResponse(first.toJson().toString())
                method == "GET" && path.contains("/inbox/task-00000002.json?") ->
                    contentResponse(second.toJson().toString())
                else -> GitHubHttpResponse(500, "unexpected $method $path")
            }
        }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now },
            onInvalidInboxEntry = { rejected += it }
        )

        assertTrue(client.listInboxTasks().isEmpty())
        assertEquals(setOf(first.taskId, second.taskId), rejected.toSet())
    }

    @Test
    fun rejectsTruncatedInboxTreeInsteadOfSilentlyMissingTasks() {
        val transport = FakeTransport { _, path, _ ->
            when {
                path.endsWith("/git/ref/heads/main") ->
                    GitHubHttpResponse(200, """{"object":{"sha":"commit-sha"}}""")
                path.endsWith("/git/commits/commit-sha") ->
                    GitHubHttpResponse(200, """{"tree":{"sha":"root-tree"}}""")
                path.endsWith("/git/trees/root-tree") ->
                    GitHubHttpResponse(200, """{"truncated":true,"tree":[]}""")
                else -> GitHubHttpResponse(500, "unexpected $path")
            }
        }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )

        val error = assertThrows(IllegalArgumentException::class.java) {
            client.listInboxTasks()
        }
        assertTrue(error.message!!.contains("truncated"))
    }

    @Test
    fun readsPublishedResultAndChecksTaskIdentity() {
        val expected = result()
        val transport = FakeTransport { method, path, _ ->
            assertEquals("GET", method)
            assertTrue(path.endsWith("/bridge/v1/results/task-00000001.json?ref=main"))
            contentResponse(expected.toJson().toString())
        }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )
        assertEquals(PeeLinkStatus.COMPLETED, client.readResult("task-00000001")?.status)
    }

    @Test
    fun missingDependencyResultIsNotConsideredCompleted() {
        val transport = FakeTransport { _, _, _ -> GitHubHttpResponse(404, "not found") }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )
        assertEquals(null, client.readResult("task-00000002"))
    }

    @Test
    fun rejectsResultWhoseTaskIdDoesNotMatchRequestedPath() {
        val other = result("task-00000002")
        val transport = FakeTransport { _, _, _ -> contentResponse(other.toJson().toString()) }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )
        assertThrows(IllegalArgumentException::class.java) {
            client.readResult("task-00000001")
        }
    }

    @Test
    fun treatsMissingInboxDirectoryAsEmptyQueue() {
        val transport = FakeTransport { _, path, _ ->
            when {
                path.endsWith("/git/ref/heads/main") ->
                    GitHubHttpResponse(200, """{"object":{"sha":"commit-sha"}}""")
                path.endsWith("/git/commits/commit-sha") ->
                    GitHubHttpResponse(200, """{"tree":{"sha":"root-tree"}}""")
                path.endsWith("/git/trees/root-tree") ->
                    GitHubHttpResponse(200, """{"truncated":false,"tree":[]}""")
                else -> GitHubHttpResponse(500, "unexpected $path")
            }
        }
        val client = PeeLinkGitHubQueueClient("owner/project", "main", { "token" }, transport, FakeLedger(), { now })
        assertTrue(client.listInboxTasks().isEmpty())
    }

    @Test
    fun skipsExpiredTaskWithoutStarvingValidSibling() {
        val expired = task(expiry = now.minusSeconds(1))
        val valid = task(id = "task-00000002")
        val invalidEntries = mutableListOf<String>()
        val transport = FakeTransport { method, path, _ ->
            when {
                path.endsWith("/git/ref/heads/main") ->
                    GitHubHttpResponse(200, """{"object":{"sha":"commit-sha"}}""")
                path.endsWith("/git/commits/commit-sha") ->
                    GitHubHttpResponse(200, """{"tree":{"sha":"root-tree"}}""")
                path.endsWith("/git/trees/root-tree") ->
                    GitHubHttpResponse(200, """{"truncated":false,"tree":[{"path":"bridge","type":"tree","sha":"bridge-tree"}]}""")
                path.endsWith("/git/trees/bridge-tree") ->
                    GitHubHttpResponse(200, """{"truncated":false,"tree":[{"path":"v1","type":"tree","sha":"v1-tree"}]}""")
                path.endsWith("/git/trees/v1-tree") ->
                    GitHubHttpResponse(200, """{"truncated":false,"tree":[{"path":"inbox","type":"tree","sha":"inbox-tree"}]}""")
                path.endsWith("/git/trees/inbox-tree") ->
                    GitHubHttpResponse(200, """{"truncated":false,"tree":[
                        {"path":"task-00000001.json","type":"blob","sha":"task-blob-1"},
                        {"path":"task-00000002.json","type":"blob","sha":"task-blob-2"}
                    ]}""")
                path.contains("task-00000001.json") -> contentResponse(expired.toJson().toString())
                path.contains("task-00000002.json") -> contentResponse(valid.toJson().toString())
                else -> GitHubHttpResponse(500, "unexpected $method $path")
            }
        }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now },
            onInvalidInboxEntry = invalidEntries::add
        )

        val tasks = client.listInboxTasks()

        assertEquals(listOf(valid.taskId), tasks.map { it.taskId })
        assertEquals(listOf(expired.taskId), invalidEntries)
    }

    @Test
    fun rejectsTaskThatExpiresAfterInboxDiscoveryBeforeClaim() {
        val transport = FakeTransport { _, _, _ -> GitHubHttpResponse(500, "must not be called") }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(),
            { now.plusSeconds(601) }
        )

        try {
            client.claimTask(task(expiry = now.plusSeconds(600)), "device-0000001")
            fail("Expired task must not be claimed")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("expired"))
        }
        assertTrue(transport.calls.isEmpty())
    }

    @Test
    fun createsGlobalAndTaskClaimMarkersAndPersistsIdempotencyKey() {
        val ledger = FakeLedger()
        val putPaths = mutableListOf<String>()
        val transport = FakeTransport { method, path, body ->
            if (method == "GET") {
                GitHubHttpResponse(404, "not found")
            } else {
                assertEquals("PUT", method)
                putPaths.add(path)
                val request = JSONObject(body!!)
                assertEquals("main", request.getString("branch"))
                val envelopeJson = String(
                    java.util.Base64.getDecoder().decode(request.getString("content")),
                    Charsets.UTF_8
                )
                val envelope = JSONObject(envelopeJson)
                assertEquals("device-0000001", envelope.getString("claimed_by"))
                assertEquals("task-00000001", envelope.getString("task_id"))
                assertEquals("idem-00000001", envelope.getString("idempotency_key"))
                assertEquals("1.0", envelope.getString("protocol_version"))
                if (path.endsWith("/bridge/v1/claimed/idempotency/idem-00000001.json")) {
                    assertEquals("PEE Link: reserve idempotency key idem-00000001", request.getString("message"))
                } else {
                    assertTrue(path.endsWith("/bridge/v1/claimed/task-00000001.json"))
                    assertEquals("PEE Link: claim task-00000001", request.getString("message"))
                }
                GitHubHttpResponse(201, """{"commit":{"sha":"claim-commit"}}""")
            }
        }
        val client = PeeLinkGitHubQueueClient("owner/project", "main", { "token" }, transport, ledger, { now })

        assertEquals(PeeLinkClaimOutcome.CLAIMED, client.claimTask(task(), "device-0000001"))
        assertTrue(ledger.isClaimed("idem-00000001"))
        assertFalse(ledger.isCompleted("idem-00000001"))
        assertEquals(2, putPaths.size)
        assertTrue(putPaths[0].endsWith("/bridge/v1/claimed/idempotency/idem-00000001.json"))
        assertTrue(putPaths[1].endsWith("/bridge/v1/claimed/task-00000001.json"))
    }

    @Test
    fun recognizesClaimAlreadyOwnedByThisDeviceAfterRestart() {
        val ledger = FakeLedger()
        val envelope = JSONObject()
            .put("protocol_version", "1.0")
            .put("claimed_by", "device-0000001")
            .put("task_id", "task-00000001")
            .put("idempotency_key", "idem-00000001")
            .put("claimed_at", now.toString())
        val transport = FakeTransport { method, path, _ ->
            if (method == "PUT") GitHubHttpResponse(422, "already exists")
            else contentResponse(envelope.toString())
        }
        val client = PeeLinkGitHubQueueClient("owner/project", "main", { "token" }, transport, ledger, { now })

        assertEquals(
            PeeLinkClaimOutcome.ALREADY_CLAIMED_BY_THIS_DEVICE,
            client.claimTask(task(), "device-0000001")
        )
        assertTrue(ledger.isClaimed("idem-00000001"))
        assertFalse(ledger.isCompleted("idem-00000001"))
    }


    @Test
    fun rejectsClaimWhoseIdempotencyKeyDoesNotMatchTask() {
        val envelope = JSONObject()
            .put("protocol_version", "1.0")
            .put("task_id", "task-00000001")
            .put("idempotency_key", "idem-99999999")
            .put("claimed_by", "device-0000001")
            .put("claimed_at", now.toString())
        val transport = FakeTransport { method, _, _ ->
            if (method == "PUT") GitHubHttpResponse(422, "already exists")
            else contentResponse(envelope.toString())
        }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )
        assertThrows(IllegalArgumentException::class.java) {
            client.claimTask(task(), "device-0000001")
        }
    }

    @Test
    fun completedIdempotencyKeyCannotBeClaimedAgain() {
        val ledger = FakeLedger().apply { recordCompleted("idem-00000001") }
        val transport = FakeTransport { _, _, _ -> GitHubHttpResponse(500, "must not be called") }
        val client = PeeLinkGitHubQueueClient("owner/project", "main", { "token" }, transport, ledger, { now })

        assertEquals(PeeLinkClaimOutcome.ALREADY_PROCESSED, client.claimTask(task(), "device-0000001"))
        assertTrue(transport.calls.isEmpty())
    }

    @Test
    fun doesNotTakeClaimOwnedByAnotherDevice() {
        val ledger = FakeLedger()
        val envelope = JSONObject()
            .put("protocol_version", "1.0")
            .put("task_id", "task-00000001")
            .put("idempotency_key", "idem-00000001")
            .put("claimed_by", "device-other-001")
            .put("claimed_at", now.toString())
        val transport = FakeTransport { method, _, _ ->
            if (method == "PUT") GitHubHttpResponse(422, "already exists")
            else contentResponse(envelope.toString())
        }
        val client = PeeLinkGitHubQueueClient("owner/project", "main", { "token" }, transport, ledger, { now })

        assertEquals(
            PeeLinkClaimOutcome.CLAIMED_BY_ANOTHER_DEVICE,
            client.claimTask(task(), "device-0000001")
        )
        assertFalse(ledger.isClaimed("idem-00000001"))
        assertFalse(ledger.isCompleted("idem-00000001"))
        assertTrue(ledger.isClaimedByAnotherDevice("task-00000001"))
    }

    @Test
    fun inspectsOldRemoteClaimAsStaleWithoutTakingItOver() {
        val envelope = JSONObject()
            .put("protocol_version", "1.0")
            .put("task_id", "task-00000001")
            .put("idempotency_key", "idem-00000001")
            .put("claimed_by", "device-other-001")
            .put("claimed_at", now.minusSeconds(13 * 60L).toString())
        val transport = FakeTransport { _, _, _ -> contentResponse(envelope.toString()) }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )

        val claim = client.inspectClaim("task-00000001")!!
        assertEquals("device-other-001", claim.claimedBy)
        assertTrue(claim.isStale(now))
        assertEquals(13L, claim.ageMinutes(now))
        assertEquals(1, transport.calls.size)
    }


    @Test
    fun rejectsClaimWithUnsupportedProtocolOrMissingIdentityFields() {
        val invalidEnvelopes = listOf(
            JSONObject().put("protocol_version", "9.0")
                .put("task_id", "task-00000001").put("idempotency_key", "idem-00000001")
                .put("claimed_by", "device-other-001").put("claimed_at", now.toString()),
            JSONObject().put("protocol_version", "1.0")
                .put("task_id", "task-00000002").put("idempotency_key", "idem-00000001")
                .put("claimed_by", "device-other-001").put("claimed_at", now.toString()),
            JSONObject().put("protocol_version", "1.0")
                .put("task_id", "task-00000001").put("idempotency_key", "bad")
                .put("claimed_by", "device-other-001").put("claimed_at", now.toString()),
            JSONObject().put("protocol_version", "1.0")
                .put("task_id", "task-00000001").put("idempotency_key", "idem-00000001")
                .put("claimed_by", "bad").put("claimed_at", now.toString()),
            JSONObject().put("protocol_version", "1.0")
                .put("task_id", "task-00000001").put("idempotency_key", "idem-00000001")
                .put("claimed_by", "device-other-001").put("claimed_at", "not-an-instant")
        )
        invalidEnvelopes.forEach { envelope ->
            val transport = FakeTransport { _, _, _ -> contentResponse(envelope.toString()) }
            val client = PeeLinkGitHubQueueClient(
                "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
            )
            assertThrows(IllegalArgumentException::class.java) {
                client.inspectClaim("task-00000001")
            }
        }
    }

    @Test
    fun rejectsClaimTimestampFarInFuture() {
        val envelope = JSONObject()
            .put("protocol_version", "1.0")
            .put("task_id", "task-00000001")
            .put("idempotency_key", "idem-00000001")
            .put("claimed_by", "device-other-001")
            .put("claimed_at", now.plusSeconds(6 * 60L).toString())
        val transport = FakeTransport { _, _, _ -> contentResponse(envelope.toString()) }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )
        assertThrows(IllegalArgumentException::class.java) {
            client.inspectClaim("task-00000001")
        }
    }

    @Test
    fun unknownOrFutureClaimTimestampIsNeverClassifiedAsStale() {
        val missingTimestamp = PeeLinkClaimInspection("task-00000001", "device-other-001", null)
        val futureTimestamp = PeeLinkClaimInspection(
            "task-00000001", "device-other-001", now.plusSeconds(60)
        )
        assertFalse(missingTimestamp.isStale(now))
        assertFalse(futureTimestamp.isStale(now))
    }

    @Test
    fun publishesNewResultToResultsDirectory() {
        val ledger = FakeLedger().apply { cacheResult("idem-00000001", result()) }
        val transport = FakeTransport { method, path, body ->
            when {
                method == "GET" -> GitHubHttpResponse(404, "not found")
                method == "PUT" -> {
                    assertTrue(path.endsWith("/bridge/v1/results/task-00000001.json"))
                    val payload = JSONObject(body!!)
                    val decoded = String(Base64Wire.decode(payload.getString("content")), Charsets.UTF_8)
                    assertEquals("completed", JSONObject(decoded).getString("status"))
                    GitHubHttpResponse(201, """{"commit":{"sha":"result-commit"}}""")
                }
                else -> GitHubHttpResponse(500, "unexpected")
            }
        }
        val client = PeeLinkGitHubQueueClient("owner/project", "main", { "token" }, transport, ledger, { now })

        assertEquals("result-commit", client.publishResult(result(), "idem-00000001"))
        assertTrue(ledger.isCompleted("idem-00000001"))
        assertEquals("task-00000001", ledger.cachedResult("idem-00000001")?.taskId)
    }

    @Test
    fun publishesRunningStateWithoutMarkingTaskCompleted() {
        val ledger = FakeLedger()
        val running = PeeLinkResult(
            taskId = "task-00000001",
            status = PeeLinkStatus.RUNNING,
            startedAt = now,
            completedAt = null,
            executionDurationMs = null,
            exitCode = null,
            structuredLogs = org.json.JSONArray(),
            errors = org.json.JSONArray(),
            testResults = org.json.JSONArray(),
            changedFiles = org.json.JSONArray(),
            artifactManifest = org.json.JSONArray(),
            retryable = true
        )
        val transport = FakeTransport { method, path, body ->
            when (method) {
                "GET" -> GitHubHttpResponse(404, "not found")
                "PUT" -> {
                    assertTrue(path.endsWith("/bridge/v1/results/task-00000001.json"))
                    val payload = JSONObject(body!!)
                    val decoded = String(
                        Base64Wire.decode(payload.getString("content")),
                        Charsets.UTF_8
                    )
                    assertEquals("running", JSONObject(decoded).getString("status"))
                    GitHubHttpResponse(201, """{"commit":{"sha":"running-commit"}}""")
                }
                else -> GitHubHttpResponse(500, "unexpected")
            }
        }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, ledger, { now }
        )

        assertEquals("running-commit", client.publishResult(running))
        assertFalse(ledger.isCompleted("idem-00000001"))
    }

    @Test
    fun updatesExistingResultUsingCurrentBlobSha() {
        val transport = FakeTransport { method, path, body ->
            when (method) {
                "GET" -> contentResponse(result().toJson().toString(), "existing-blob")
                "PUT" -> {
                    assertEquals("existing-blob", JSONObject(body!!).getString("sha"))
                    GitHubHttpResponse(200, """{"commit":{"sha":"updated-result"}}""")
                }
                else -> GitHubHttpResponse(500, "unexpected $path")
            }
        }
        val client = PeeLinkGitHubQueueClient("owner/project", "main", { "token" }, transport, FakeLedger(), { now })

        assertEquals("updated-result", client.publishResult(result()))
    }

    @Test
    fun uploadsBinaryArtifactUnderTaskScopedPath() {
        val expectedBytes = byteArrayOf(0, 1, 2, 127, -1)
        val transport = FakeTransport { method, path, body ->
            when (method) {
                "GET" -> GitHubHttpResponse(404, "not found")
                "PUT" -> {
                    assertTrue(path.endsWith("/bridge/v1/artifacts/task-00000001/reports/output.bin"))
                    val payload = JSONObject(body!!)
                    assertArrayEquals(expectedBytes, Base64Wire.decode(payload.getString("content")))
                    GitHubHttpResponse(201, """{"commit":{"sha":"artifact-commit"}}""")
                }
                else -> GitHubHttpResponse(500, "unexpected")
            }
        }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )

        val manifest = client.uploadArtifact("task-00000001", "reports/output.bin", expectedBytes)
        assertEquals("reports/output.bin", manifest.getString("path"))
        assertEquals(5, manifest.getInt("size_bytes"))
        assertEquals("artifact-commit", manifest.getString("commit_sha"))
        assertEquals(2, transport.calls.size)
    }

    @Test
    fun artifactRetryUpdatesExistingFileUsingItsBlobSha() {
        val bytes = byteArrayOf(10, 20, 30)
        val transport = FakeTransport { method, path, body ->
            when (method) {
                "GET" -> contentResponse("old", "artifact-existing-sha")
                "PUT" -> {
                    assertTrue(path.endsWith("/bridge/v1/artifacts/task-00000001/output.bin"))
                    assertEquals("artifact-existing-sha", JSONObject(body!!).getString("sha"))
                    assertArrayEquals(bytes, Base64Wire.decode(JSONObject(body).getString("content")))
                    GitHubHttpResponse(200, """{"commit":{"sha":"artifact-updated"}}""")
                }
                else -> GitHubHttpResponse(500, "unexpected")
            }
        }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )
        assertEquals(
            "artifact-updated",
            client.uploadArtifact("task-00000001", "output.bin", bytes).getString("commit_sha")
        )
    }

    @Test
    fun artifactUploadRejectsTraversalBeforeNetwork() {
        val transport = FakeTransport { _, _, _ -> GitHubHttpResponse(500, "must not be called") }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )
        try {
            client.uploadArtifact("task-00000001", "../private.txt", byteArrayOf(1))
            fail("Expected traversal path to be rejected")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        assertTrue(transport.calls.isEmpty())
    }

    @Test
    fun artifactUploadEnforcesPerFileLimitBeforeNetwork() {
        val transport = FakeTransport { _, _, _ -> GitHubHttpResponse(500, "must not be called") }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )
        try {
            client.uploadArtifact(
                "task-00000001",
                "output.bin",
                ByteArray(PeeLinkGitHubQueueClient.MAX_ARTIFACT_BYTES + 1)
            )
            fail("Expected artifact size limit to be enforced")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        assertTrue(transport.calls.isEmpty())
    }

    @Test
    fun createsOneTimeRerunApprovalForTask() {
        val transport = FakeTransport { method, path, body ->
            when {
                method == "GET" && path.contains("/bridge/v1/inbox/") ->
                    contentResponse(approvalTask().toJson().toString())
                method == "GET" && path.contains("/bridge/v1/results/") ->
                    contentResponse(needsApprovalResult().toJson().toString())
                method == "GET" -> GitHubHttpResponse(404, "not found")
                method == "PUT" -> {
                    assertTrue(path.endsWith("/bridge/v1/control/task-00000001.json"))
                    val payload = JSONObject(body!!)
                    assertEquals("main", payload.getString("branch"))
                    val marker = JSONObject(String(
                        Base64Wire.decode(payload.getString("content")), Charsets.UTF_8
                    ))
                    assertEquals("1.0", marker.getString("protocol_version"))
                    assertEquals("task-00000001", marker.getString("task_id"))
                    assertEquals("approve_rerun", marker.getString("action"))
                    assertTrue(marker.getString("approval_id").isNotBlank())
                    Instant.parse(marker.getString("approved_at"))
                    GitHubHttpResponse(201, "{}")
                }
                else -> GitHubHttpResponse(500, "unexpected")
            }
        }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )

        assertTrue(client.createRerunApproval("task-00000001").isNotBlank())
        assertEquals(4, transport.calls.size)
    }

    @Test
    fun consumesRerunApprovalExactlyOnceUsingCurrentBlobSha() {
        val pending = JSONObject()
            .put("protocol_version", "1.0")
            .put("task_id", "task-00000001")
            .put("action", "approve_rerun")
            .put("approval_id", "approval-0000001")
            .put("approved_at", now.toString())
        var consumed = false
        val transport = FakeTransport { method, path, body ->
            when (method) {
                "GET" -> {
                    assertTrue(path.endsWith("/bridge/v1/control/task-00000001.json?ref=main"))
                    contentResponse(
                        if (consumed) JSONObject(pending.toString())
                            .put("action", "approval_consumed")
                            .put("consumed_at", now.plusSeconds(1).toString()).toString()
                        else pending.toString(),
                        "approval-blob-sha"
                    )
                }
                "PUT" -> {
                    val payload = JSONObject(body!!)
                    assertEquals("approval-blob-sha", payload.getString("sha"))
                    val marker = JSONObject(String(
                        Base64Wire.decode(payload.getString("content")), Charsets.UTF_8
                    ))
                    assertEquals("approval_consumed", marker.getString("action"))
                    assertEquals("approval-0000001", marker.getString("approval_id"))
                    consumed = true
                    GitHubHttpResponse(200, "{}")
                }
                else -> GitHubHttpResponse(500, "unexpected")
            }
        }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )

        assertTrue(client.consumeRerunApproval("task-00000001"))
        assertFalse(client.consumeRerunApproval("task-00000001"))
        assertEquals(3, transport.calls.size)
    }

    @Test
    fun cannotReplacePendingApprovalOrCancellationMarker() {
        listOf("approve_rerun", "cancel").forEach { action ->
            val marker = JSONObject()
                .put("protocol_version", "1.0")
                .put("task_id", "task-00000001")
                .put("action", action)
            val transport = FakeTransport { method, path, _ ->
                when {
                    method == "GET" && path.contains("/bridge/v1/inbox/") ->
                        contentResponse(approvalTask().toJson().toString())
                    method == "GET" && path.contains("/bridge/v1/results/") ->
                        contentResponse(needsApprovalResult().toJson().toString())
                    method == "GET" -> contentResponse(marker.toString())
                    else -> GitHubHttpResponse(500, "must not overwrite active control")
                }
            }
            val client = PeeLinkGitHubQueueClient(
                "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
            )
            try {
                client.createRerunApproval("task-00000001")
                fail("An active control marker must not be overwritten")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message!!.contains("control request"))
            }
            assertEquals(3, transport.calls.size)
        }
    }

    @Test
    fun localRerunApprovalJournalSurvivesUntilExecutionStartIsDurable() {
        val ledger = FakeLedger()
        val key = "idem-00000001"

        ledger.markPendingApprovedRerun(key, "task-00000001")
        assertTrue(ledger.hasPendingApprovedRerun(key, "task-00000001"))
        assertFalse(ledger.hasPendingApprovedRerun(key, "task-00000002"))
        // A crash before executionStarted is persisted leaves the approval
        // available for the worker to resume the already-authorized attempt.
        assertFalse(ledger.isExecutionInProgress(key))
        assertTrue(ledger.hasPendingApprovedRerun(key, "task-00000001"))

        ledger.markExecutionStarted(key)
        ledger.clearPendingApprovedRerun(key, "task-00000001")
        assertTrue(ledger.isExecutionInProgress(key))
        assertFalse(ledger.hasPendingApprovedRerun(key, "task-00000001"))
    }

    @Test
    fun inspectsGlobalClaimWhenTaskScopedMarkerIsMissing() {
        val expected = task()
        val envelope = JSONObject()
            .put("protocol_version", "1.0")
            .put("task_id", expected.taskId)
            .put("idempotency_key", expected.idempotencyKey)
            .put("claimed_by", "device-remote-001")
            .put("claimed_at", now.minusSeconds(90).toString())
        val transport = FakeTransport { method, path, _ ->
            assertEquals("GET", method)
            when {
                path.endsWith("/bridge/v1/claimed/${expected.taskId}.json?ref=main") ->
                    GitHubHttpResponse(404, "missing")
                path.endsWith("/bridge/v1/claimed/idempotency/${expected.idempotencyKey}.json?ref=main") ->
                    contentResponse(envelope.toString())
                else -> GitHubHttpResponse(500, "unexpected $path")
            }
        }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )

        val inspection = client.inspectClaim(expected.taskId, expected.idempotencyKey)

        assertEquals(expected.taskId, inspection?.taskId)
        assertEquals("device-remote-001", inspection?.claimedBy)
        assertEquals(now.minusSeconds(90), inspection?.claimedAt)
        assertEquals(2, transport.calls.size)
    }

    @Test
    fun rejectsGlobalClaimEnvelopeForDifferentTaskDuringInspection() {
        val expected = task()
        val envelope = JSONObject()
            .put("protocol_version", "1.0")
            .put("task_id", "task-00000002")
            .put("idempotency_key", expected.idempotencyKey)
            .put("claimed_by", "device-remote-001")
            .put("claimed_at", now.toString())
        val transport = FakeTransport { _, path, _ ->
            when {
                path.endsWith("/bridge/v1/claimed/${expected.taskId}.json?ref=main") ->
                    GitHubHttpResponse(404, "missing")
                path.endsWith("/bridge/v1/claimed/idempotency/${expected.idempotencyKey}.json?ref=main") ->
                    contentResponse(envelope.toString())
                else -> GitHubHttpResponse(500, "unexpected $path")
            }
        }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )

        assertThrows(IllegalArgumentException::class.java) {
            client.inspectClaim(expected.taskId, expected.idempotencyKey)
        }
    }

    @Test
    fun detectsAnotherDeviceFromGlobalClaimBeforeTaskMarkerExists() {
        val expected = task()
        val envelope = JSONObject()
            .put("protocol_version", "1.0")
            .put("task_id", expected.taskId)
            .put("idempotency_key", expected.idempotencyKey)
            .put("claimed_by", "device-remote-001")
            .put("claimed_at", now.toString())
        val remoteFiles = mutableMapOf(
            "bridge/v1/claimed/idempotency/${expected.idempotencyKey}.json" to
                (envelope.toString() to "global-sha")
        )
        val transport = FakeTransport { method, path, body ->
            val relativePath = path.substringBefore("?").substringAfter("/contents/")
            when (method) {
                "GET" -> remoteFiles[relativePath]?.let { contentResponse(it.first, it.second) }
                    ?: GitHubHttpResponse(404, "missing")
                "PUT" -> {
                    val payload = JSONObject(body!!)
                    val content = String(Base64Wire.decode(payload.getString("content")), Charsets.UTF_8)
                    if (relativePath in remoteFiles) GitHubHttpResponse(422, "exists")
                    else {
                        remoteFiles[relativePath] = content to "task-sha"
                        GitHubHttpResponse(201, "{}")
                    }
                }
                else -> GitHubHttpResponse(500, "unexpected")
            }
        }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )

        assertEquals(
            PeeLinkClaimOutcome.CLAIMED_BY_ANOTHER_DEVICE,
            client.claimTask(expected, "device-local-001")
        )
        assertFalse("bridge/v1/claimed/${expected.taskId}.json" in remoteFiles)
    }

    @Test
    fun base64WireRoundTripsUtf8AndPaddingCases() {
        listOf("", "a", "ab", "abc", "PEE Link ✓", "line one\nline two").forEach { value ->
            assertEquals(value, String(Base64Wire.decode(Base64Wire.encode(value.toByteArray(Charsets.UTF_8))), Charsets.UTF_8))
        }
    }

    @Test
    fun concurrentDevicesAtomicallyCompeteForTheSameIdempotencyKey() {
        val first = task(id = "task-00000001", key = "idem-race-000001")
        val second = task(id = "task-00000002", key = "idem-race-000001")
        val remoteFiles = mutableMapOf<String, Pair<String, String>>()
        val globalWriteBarrier = CyclicBarrier(2)
        val transport = FakeTransport { method, path, body ->
            val relativePath = path.substringBefore("?").substringAfter("/contents/")
            when (method) {
                "GET" -> synchronized(remoteFiles) {
                    remoteFiles[relativePath]?.let { contentResponse(it.first, it.second) }
                        ?: GitHubHttpResponse(404, "not found")
                }
                "PUT" -> {
                    val payload = JSONObject(body!!)
                    val content = String(
                        Base64Wire.decode(payload.getString("content")),
                        Charsets.UTF_8
                    )
                    if (relativePath == "bridge/v1/claimed/idempotency/idem-race-000001.json") {
                        globalWriteBarrier.await(5, TimeUnit.SECONDS)
                    }
                    synchronized(remoteFiles) {
                        if (relativePath in remoteFiles) {
                            GitHubHttpResponse(422, "already exists")
                        } else {
                            remoteFiles[relativePath] = content to "sha-${remoteFiles.size}"
                            GitHubHttpResponse(201, """{"commit":{"sha":"claim-commit"}}""")
                        }
                    }
                }
                else -> GitHubHttpResponse(500, "unexpected")
            }
        }
        val firstClient = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )
        val secondClient = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )
        val pool = Executors.newFixedThreadPool(2)
        try {
            val firstResult = pool.submit<PeeLinkClaimOutcome> {
                firstClient.claimTask(first, "device-00000001")
            }
            val secondResult = pool.submit<PeeLinkClaimOutcome> {
                secondClient.claimTask(second, "device-00000002")
            }
            val outcomes = listOf(
                firstResult.get(10, TimeUnit.SECONDS),
                secondResult.get(10, TimeUnit.SECONDS)
            )
            assertEquals(1, outcomes.count { it == PeeLinkClaimOutcome.CLAIMED })
            assertEquals(1, outcomes.count { it == PeeLinkClaimOutcome.IDEMPOTENCY_KEY_CONFLICT })
            assertTrue("bridge/v1/claimed/idempotency/idem-race-000001.json" in remoteFiles)
            val taskMarkers = synchronized(remoteFiles) {
                remoteFiles.keys.filter {
                    it.startsWith("bridge/v1/claimed/task-")
                }
            }
            assertEquals(1, taskMarkers.size)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun globalIdempotencyClaimPreventsDifferentTaskIdsFromClaimingSameOperation() {
        val first = task(id = "task-00000001", key = "idem-shared-001")
        val second = task(id = "task-00000002", key = "idem-shared-001")
        val remoteFiles = mutableMapOf<String, Pair<String, String>>()
        val transport = FakeTransport { method, path, body ->
            val relativePath = path.substringBefore("?").substringAfter("/contents/")
            when (method) {
                "GET" -> {
                    val stored = remoteFiles[relativePath]
                    if (stored == null) GitHubHttpResponse(404, "not found")
                    else contentResponse(stored.first, stored.second)
                }
                "PUT" -> {
                    val payload = JSONObject(body!!)
                    val content = String(
                        Base64Wire.decode(payload.getString("content")),
                        Charsets.UTF_8
                    )
                    if (relativePath in remoteFiles) {
                        GitHubHttpResponse(422, "already exists")
                    } else {
                        remoteFiles[relativePath] = content to "sha-${remoteFiles.size}"
                        GitHubHttpResponse(201, """{"commit":{"sha":"claim-commit"}}""")
                    }
                }
                else -> GitHubHttpResponse(500, "unexpected")
            }
        }
        val firstClient = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )
        val secondClient = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )

        assertEquals(PeeLinkClaimOutcome.CLAIMED, firstClient.claimTask(first, "device-00000001"))
        assertEquals(
            PeeLinkClaimOutcome.IDEMPOTENCY_KEY_CONFLICT,
            secondClient.claimTask(second, "device-00000002")
        )
        assertTrue("bridge/v1/claimed/idempotency/idem-shared-001.json" in remoteFiles)
        assertTrue("bridge/v1/claimed/task-00000001.json" in remoteFiles)
        assertFalse("bridge/v1/claimed/task-00000002.json" in remoteFiles)
    }

    @Test
    fun sameDeviceCanResumeAfterGlobalMarkerWasCreatedButTaskMarkerWasNot() {
        val expected = task()
        val remoteFiles = mutableMapOf<String, Pair<String, String>>()
        var failTaskMarkerOnce = true
        val transport = FakeTransport { method, path, body ->
            val relativePath = path.substringBefore("?").substringAfter("/contents/")
            when (method) {
                "GET" -> {
                    val stored = remoteFiles[relativePath]
                    if (stored == null) GitHubHttpResponse(404, "not found")
                    else contentResponse(stored.first, stored.second)
                }
                "PUT" -> {
                    val payload = JSONObject(body!!)
                    val content = String(
                        Base64Wire.decode(payload.getString("content")),
                        Charsets.UTF_8
                    )
                    if (relativePath in remoteFiles) {
                        GitHubHttpResponse(422, "already exists")
                    } else if (relativePath.endsWith("/${expected.taskId}.json") && failTaskMarkerOnce) {
                        failTaskMarkerOnce = false
                        GitHubHttpResponse(503, "temporary failure")
                    } else {
                        remoteFiles[relativePath] = content to "sha-${remoteFiles.size}"
                        GitHubHttpResponse(201, """{"commit":{"sha":"claim-commit"}}""")
                    }
                }
                else -> GitHubHttpResponse(500, "unexpected")
            }
        }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )

        assertThrows(GitHubApiException::class.java) {
            client.claimTask(expected, "device-00000001")
        }
        assertEquals(
            PeeLinkClaimOutcome.CLAIMED,
            client.claimTask(expected, "device-00000001")
        )
    }


    @Test
    fun downloadsBinaryInputOnlyFromTaskScopedRepositoryPath() {
        val bytes = byteArrayOf(0, 1, 2, 10, 13, -1)
        val transport = FakeTransport { method, path, _ ->
            assertEquals("GET", method)
            assertEquals(
                "/repos/owner/project/contents/bridge/v1/inputs/task-00000001/assets/raw.bin?ref=main",
                path
            )
            GitHubHttpResponse(200, JSONObject()
                .put("encoding", "base64")
                .put("size", bytes.size)
                .put("content", Base64Wire.encode(bytes).chunked(4).joinToString("\n"))
                .toString())
        }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )
        assertArrayEquals(bytes, client.downloadInputFile("task-00000001", "assets/raw.bin", 64))
    }

    @Test
    fun downloadsOneByteInputWithinBase64EncodedSizeBound() {
        val bytes = byteArrayOf(0x7f)
        val transport = FakeTransport { _, _, _ ->
            GitHubHttpResponse(200, JSONObject()
                .put("encoding", "base64")
                .put("size", bytes.size)
                .put("content", Base64Wire.encode(bytes))
                .toString())
        }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )
        assertArrayEquals(bytes, client.downloadInputFile("task-00000001", "one.bin", 1))
    }

    @Test
    fun rejectsUnsafeInputPathBeforeNetworkRequest() {
        val transport = FakeTransport { _, _, _ ->
            fail("Unsafe input path must not reach GitHub")
            GitHubHttpResponse(500, "unexpected")
        }
        val client = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, transport, FakeLedger(), { now }
        )
        assertThrows(IllegalArgumentException::class.java) {
            client.downloadInputFile("task-00000001", "../outside.bin", 64)
        }
        assertTrue(transport.calls.isEmpty())
    }

    @Test
    fun rejectsMissingAndOversizedInputFiles() {
        val missing = FakeTransport { _, _, _ -> GitHubHttpResponse(404, "not found") }
        val missingClient = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, missing, FakeLedger(), { now }
        )
        assertThrows(IllegalStateException::class.java) {
            missingClient.downloadInputFile("task-00000001", "data/input.bin", 64)
        }

        val tooLargeBytes = ByteArray(65) { 1 }
        val oversized = FakeTransport { _, _, _ ->
            GitHubHttpResponse(200, JSONObject()
                .put("encoding", "base64")
                .put("size", tooLargeBytes.size)
                .put("content", Base64Wire.encode(tooLargeBytes))
                .toString())
        }
        val oversizedClient = PeeLinkGitHubQueueClient(
            "owner/project", "main", { "token" }, oversized, FakeLedger(), { now }
        )
        assertThrows(IllegalArgumentException::class.java) {
            oversizedClient.downloadInputFile("task-00000001", "data/input.bin", 64)
        }
    }

}
