package com.example.folderbridge.share

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.folderbridge.media.AlbumMediaItem

object OneDriveShareLauncher {

    private const val ONEDRIVE_PACKAGE = "com.microsoft.skydrive"
    private const val MAX_URIS_PER_INTENT = 30

    fun isOneDriveInstalled(context: Context): Boolean {
        return runCatching {
            context.packageManager.getPackageInfo(ONEDRIVE_PACKAGE, 0)
            true
        }.getOrDefault(false)
    }

    /**
     * Safely sends files to OneDrive (or falls back to Android Chooser if OneDrive
     * rejects direct package targeting or is not installed), capping the URI list
     * per Intent so Android never throws TransactionTooLargeException.
     */
    fun sendToOneDrive(
        context: Context,
        items: List<AlbumMediaItem>,
        destinationLabel: String
    ): Result<Pair<Int, Int>> {
        if (items.isEmpty()) {
            return Result.failure(IllegalArgumentException("No files found in the selected folder(s)."))
        }

        val batch = items.take(MAX_URIS_PER_INTENT)
        val uris = ArrayList<Uri>(batch.map { it.uri })
        val isSingle = uris.size == 1

        fun buildBaseIntent(): Intent {
            val intent = if (isSingle) {
                Intent(Intent.ACTION_SEND).apply {
                    type = batch.first().mimeType
                    putExtra(Intent.EXTRA_STREAM, uris.first())
                }
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "*/*"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                }
            }
            intent.putExtra(Intent.EXTRA_SUBJECT, "Upload to OneDrive/$destinationLabel")
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

            runCatching {
                val clipData = ClipData.newRawUri("FolderBridge Upload", uris.first())
                for (i in 1 until uris.size) {
                    clipData.addItem(ClipData.Item(uris[i]))
                }
                intent.clipData = clipData
            }
            return intent
        }

        // Attempt 1: Direct launch to Microsoft OneDrive app if installed
        if (isOneDriveInstalled(context)) {
            val directAttempt = runCatching {
                val directIntent = buildBaseIntent().apply {
                    setPackage(ONEDRIVE_PACKAGE)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(directIntent)
            }
            if (directAttempt.isSuccess) {
                return Result.success(Pair(uris.size, items.size))
            }
        }

        // Attempt 2: System Share Chooser fallback (never crashes with ActivityNotFoundException)
        return runCatching {
            val chooser = Intent.createChooser(
                buildBaseIntent(),
                "Select OneDrive to upload ${uris.size} file(s)"
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            Pair(uris.size, items.size)
        }
    }
}
