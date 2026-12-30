package com.workbuddy.wordbook

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.Cursor
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 应用内自动更新：
 * 启动时访问 UPDATE_URL 的 update.json，
 * 若云端 versionCode 更大则弹窗，确认后下载 APK 并提示安装。
 */
object Updater {

    /** 更新配置地址（发布后回填） */
    const val UPDATE_URL =
        "https://taotao-wordbook.app.workbuddy.host/update.json?sharecode=Z7F54XR25L"

    data class UpdateInfo(
        val versionCode: Int,
        val versionName: String,
        val notes: String,
        val apkUrl: String
    )

    private fun currentVersionCode(activity: Activity): Int = try {
        val pm = activity.packageManager
        pm.getPackageInfo(activity.packageName, 0).let {
            if (android.os.Build.VERSION.SDK_INT >= 28)
                it.longVersionCode.toInt() else it.versionCode
        }
    } catch (e: Exception) {
        1
    }

    /** silent = true 时无更新不提示（用于启动检查） */
    fun check(activity: Activity, silent: Boolean) {
        CoroutineScope(Dispatchers.Main).launch {
            try {
                val info = withContext(Dispatchers.IO) {
                    val body = java.net.URL(UPDATE_URL).readText()
                    val json = JSONObject(body)
                    UpdateInfo(
                        versionCode = json.getInt("versionCode"),
                        versionName = json.optString("versionName", ""),
                        notes = json.optString("notes", ""),
                        apkUrl = json.getString("apkUrl")
                    )
                }
                if (info.versionCode > currentVersionCode(activity)) {
                    showUpdateDialog(activity, info)
                } else if (!silent) {
                    Toast.makeText(activity, "已经是最新版本啦", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                if (!silent) {
                    Toast.makeText(activity, "检查更新失败，请检查网络", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun showUpdateDialog(activity: Activity, info: UpdateInfo) {
        AlertDialog.Builder(activity)
            .setTitle("发现新版本 ${info.versionName}")
            .setMessage(info.notes.ifBlank { "修复问题，优化体验" })
            .setPositiveButton("立即更新") { _, _ -> downloadApk(activity, info) }
            .setNegativeButton("下次再说", null)
            .show()
    }

    private fun downloadApk(activity: Activity, info: UpdateInfo) {
        val dm = activity.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val request = DownloadManager.Request(Uri.parse(info.apkUrl)).apply {
            setTitle("涛涛单词 ${info.versionName}")
            setMimeType("application/vnd.android.package-archive")
            setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "taotaodanci_update.apk")
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        }
        val downloadId = dm.enqueue(request)
        Toast.makeText(activity, "开始下载，完成后点击「安装」", Toast.LENGTH_LONG).show()

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1) != downloadId) return
                context.unregisterReceiver(this)
                var uri: Uri? = null
                val cursor: Cursor? = dm.query(DownloadManager.Query().setFilterById(downloadId))
                cursor?.use { c ->
                    if (c.moveToFirst()) {
                        val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                        if (status == DownloadManager.STATUS_SUCCESSFUL) {
                            uri = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI))
                                ?.let(Uri::parse)
                        }
                    }
                }
                if (uri != null) {
                    val install = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    try {
                        context.startActivity(install)
                    } catch (e: Exception) {
                        Toast.makeText(context, "下载完成，请在通知栏或下载目录中安装",
                            Toast.LENGTH_LONG).show()
                    }
                } else {
                    Toast.makeText(context, "下载失败，请重试", Toast.LENGTH_SHORT).show()
                }
            }
        }
        activity.registerReceiver(receiver, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE))
    }
}
