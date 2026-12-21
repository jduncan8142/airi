package dev.airi.app

import android.content.Context
import android.content.Intent
import dev.airi.core.AiriToolException
import dev.airi.core.AppController
import dev.airi.core.AppInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AndroidAppController(private val context: Context) : AppController {

    override suspend fun listLaunchable(): List<AppInfo> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(intent, 0)
            .map { AppInfo(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
            .distinctBy { it.packageName }
    }

    override suspend fun launch(packageName: String) {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            ?: throw AiriToolException("NOT_FOUND", "$packageName has no launcher activity")
        // A bound accessibility service is exempt from background activity-start limits.
        val launcher: Context = AiriAccessibilityService.instance ?: context
        AiriAccessibilityService.instance?.markAgentAction(800)
        withContext(Dispatchers.Main) { launcher.startActivity(intent) }
    }
}
