package com.example.data

import kotlinx.coroutines.flow.Flow

class AgentRepository(
    private val taskLogDao: TaskLogDao,
    private val routineDao: RoutineDao
) {
    val sessionsWithSteps: Flow<List<SessionWithSteps>> = taskLogDao.observeSessionsWithSteps()
    val routines: Flow<List<QuickRoutineEntity>> = routineDao.observeRoutines()

    suspend fun ensureDefaultRoutines() {
        if (routineDao.countRoutines() == 0) {
            routineDao.insertAll(
                listOf(
                    QuickRoutineEntity(
                        titleEn = "Check Battery Status",
                        titleBn = "ব্যাটারি স্ট্যাটাস দেখো",
                        prompt = "Settings open kore Battery percentage and status check koro",
                        category = "SYSTEM",
                        iconKey = "battery"
                    ),
                    QuickRoutineEntity(
                        titleEn = "Open Wi-Fi Settings",
                        titleBn = "Wi-Fi সেটিংস খোলো",
                        prompt = "Open Settings and go to Wi-Fi / Internet settings",
                        category = "CONNECTIVITY",
                        iconKey = "wifi"
                    ),
                    QuickRoutineEntity(
                        titleEn = "Quick Notifications",
                        titleBn = "নোটিফিকেশন দেখো",
                        prompt = "Pull down notifications panel and tell me what alerts are visible",
                        category = "SYSTEM",
                        iconKey = "notifications"
                    ),
                    QuickRoutineEntity(
                        titleEn = "YouTube Search",
                        titleBn = "YouTube সার্চ করো",
                        prompt = "YouTube open kore lo-fi chill music search koro",
                        category = "MEDIA",
                        iconKey = "play"
                    ),
                    QuickRoutineEntity(
                        titleEn = "Toggle Bluetooth Panel",
                        titleBn = "ব্লুটুথ প্যানেল খোলো",
                        prompt = "Open quick settings and locate Bluetooth status",
                        category = "CONNECTIVITY",
                        iconKey = "bluetooth"
                    )
                )
            )
        }
    }

    suspend fun createSession(command: String): Long =
        taskLogDao.insertSession(TaskSessionEntity(command = command))

    suspend fun recordStep(sessionId: Long, step: AgentStepLog) {
        taskLogDao.insertStep(
            ActionStepEntity(
                sessionId = sessionId,
                stepNumber = step.stepNumber,
                actionType = step.actionType,
                targetSummary = step.targetSummary,
                reasoning = step.reasoning,
                outcome = step.outcome,
                riskStatus = step.riskStatus,
                timestampMs = step.timestampMs
            )
        )
        taskLogDao.updateStepCount(sessionId, step.stepNumber)
    }

    suspend fun finishSession(
        sessionId: Long,
        status: TaskStatus,
        summary: String,
        stepCount: Int
    ) {
        taskLogDao.updateSessionStatus(
            sessionId = sessionId,
            status = status.name,
            summary = summary,
            stepCount = stepCount,
            finishedAtMs = System.currentTimeMillis()
        )
    }

    suspend fun deleteSession(sessionId: Long) = taskLogDao.deleteSession(sessionId)

    suspend fun clearAllSessions() = taskLogDao.clearAllSessions()

    suspend fun saveRoutine(
        id: Long = 0,
        titleEn: String,
        titleBn: String,
        prompt: String,
        category: String,
        iconKey: String
    ) {
        val entity = QuickRoutineEntity(
            id = id,
            titleEn = titleEn.trim(),
            titleBn = titleBn.trim().ifBlank { titleEn.trim() },
            prompt = prompt.trim(),
            category = category,
            iconKey = iconKey
        )
        if (id == 0L) {
            routineDao.insertRoutine(entity)
        } else {
            routineDao.updateRoutine(entity)
        }
    }

    suspend fun markRoutineRun(id: Long) =
        routineDao.markRun(id, System.currentTimeMillis())

    suspend fun deleteRoutine(id: Long) = routineDao.deleteRoutine(id)
}
