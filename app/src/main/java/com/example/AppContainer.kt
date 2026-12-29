package com.example

import android.content.Context
import com.example.agent.AgentController
import com.example.ai.GeminiAgentEngine
import com.example.data.AgentPreferences
import com.example.data.AgentRepository
import com.example.data.AppDatabase
import com.example.data.PreferencesRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AppContainer private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val containerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database: AppDatabase = AppDatabase.getInstance(appContext)
    val repository: AgentRepository = AgentRepository(
        taskLogDao = database.taskLogDao(),
        routineDao = database.routineDao()
    )
    val preferencesRepository: PreferencesRepository = PreferencesRepository(appContext)
    val geminiEngine: GeminiAgentEngine = GeminiAgentEngine()

    @Volatile
    var currentPreferences: AgentPreferences = AgentPreferences()
        private set

    val agentController: AgentController = AgentController(
        context = appContext,
        repository = repository,
        preferencesRepository = preferencesRepository,
        geminiEngine = geminiEngine
    )

    init {
        containerScope.launch {
            repository.ensureDefaultRoutines()
        }
        containerScope.launch {
            preferencesRepository.preferencesFlow.collect {
                currentPreferences = it
            }
        }
    }

    companion object {
        @Volatile
        private var INSTANCE: AppContainer? = null

        fun getInstance(context: Context): AppContainer {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AppContainer(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
