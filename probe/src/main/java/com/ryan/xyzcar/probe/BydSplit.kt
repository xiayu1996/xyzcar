package com.ryan.xyzcar.probe

import android.annotation.SuppressLint
import android.os.IBinder
import android.os.Parcel

/**
 * 比亚迪原生分屏：查是否支持，并请求加入 3 分屏列表（车机重启后失效）。
 * 事务编号按方法名解析，解析不到就不调用。
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi", "BlockedPrivateApi")
object BydSplit {
    data class Result(val supported: Int?, val persisted: String)

    fun request(pkg: String): Result {
        val codes = try {
            Class.forName("android.app.IActivityTaskManager\$Stub").declaredFields
                .filter { it.name.startsWith("TRANSACTION_") }
                .associate { it.isAccessible = true; it.name.removePrefix("TRANSACTION_") to it.getInt(null) }
        } catch (e: ReflectiveOperationException) {
            return Result(null, AutoCheck.describe(e))
        }
        val persisted = try {
            codes["setSplitScreenPersistentApp"]?.let { call(it, pkg) { "ok" } } ?: "none"
        } catch (e: Exception) {
            AutoCheck.describe(e)
        }
        val query = codes.keys.filter { Regex("(?i)^is\\w*support\\w*split").containsMatchIn(it) }.singleOrNull()
        val supported = try {
            query?.let { call(codes.getValue(it), pkg) { r -> r.readInt() } }
        } catch (_: Exception) {
            null
        }
        return Result(supported, persisted)
    }

    private fun <T> call(code: Int, pkg: String, read: (Parcel) -> T): T {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
            .invoke(null, "activity_task") as IBinder
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(checkNotNull(binder.interfaceDescriptor))
            data.writeString(pkg)
            check(binder.transact(code, data, reply, 0)) { "rejected" }
            reply.readException()
            return read(reply)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}
