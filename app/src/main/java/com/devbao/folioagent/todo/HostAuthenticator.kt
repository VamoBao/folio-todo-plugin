package com.devbao.folioagent.todo

import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Binder
import android.os.Process
import java.security.MessageDigest

/**
 * 每个 AIDL 方法的第一行都要调用 [requireTrustedHostUid]。
 *
 * 只放行 Host 进程：Host 的 uid 必须属于单个包 [HOST_PACKAGE]，并且安装包签名在可信集合里。
 * 校验必须在 Binder 线程完成，因为 [Binder.getCallingUid] 只在事务处理期间有意义。
 */
internal class HostAuthenticator(private val context: Context) {

    /**
     * 独立分发给第三方使用时，把 Host 的签名指纹（小写 64 位 hex）填到这里。
     * 留空表示信任「与插件同签名」的 Host，用于和 Host 一起用同一份 debug keystore 联调。
     */
    private val pinnedHostSigners: Set<String> = emptySet()

    @Throws(SecurityException::class)
    fun requireTrustedHostUid(): Int {
        val uid = Binder.getCallingUid()
        // 同进程直接调用没有经过 Binder 事务，getCallingPid() 会等于本进程，不能算可信调用方。
        if (Binder.getCallingPid() == Process.myPid()) throw SecurityException(UNTRUSTED)

        val manager = context.packageManager
        if (runCatching { manager.getPackageUid(HOST_PACKAGE, 0) }.getOrNull() != uid) {
            throw SecurityException(UNTRUSTED)
        }
        // uid 被多个包共享时无法确认调用方就是 Host 本身。
        if (manager.getPackagesForUid(uid)?.toSet() != setOf(HOST_PACKAGE)) {
            throw SecurityException(UNTRUSTED)
        }
        if (!signedByTrustedHost(manager)) throw SecurityException(UNTRUSTED)
        return uid
    }

    private fun signedByTrustedHost(manager: PackageManager): Boolean {
        val host = signers(manager, HOST_PACKAGE) ?: return false
        if (host.isEmpty()) return false
        return if (pinnedHostSigners.isNotEmpty()) {
            host.all { it in pinnedHostSigners }
        } else {
            // 回退方案只适合联调：插件与 Host 用同一份证书签名时两者指纹相同。
            host == signers(manager, context.packageName)
        }
    }

    private fun signers(manager: PackageManager, packageName: String): Set<String>? = runCatching {
        @Suppress("DEPRECATION")
        val info = manager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        info.signingInfo?.apkContentsSigners?.map(::fingerprint)?.toSet().orEmpty()
    }.getOrNull()

    private fun fingerprint(signature: Signature): String =
        MessageDigest.getInstance("SHA-256")
            .digest(signature.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val HOST_PACKAGE = "com.devbao.folioagent"
        const val UNTRUSTED = "Untrusted Host"
    }
}
