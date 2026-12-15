package io.github.mooncam.app

internal enum class DevicePhotoAccess { FULL, SELECTED, NONE }

internal fun classifyDevicePhotoAccess(allPhotos: Boolean, selectedPhotos: Boolean): DevicePhotoAccess = when {
    allPhotos -> DevicePhotoAccess.FULL
    selectedPhotos -> DevicePhotoAccess.SELECTED
    else -> DevicePhotoAccess.NONE
}

internal fun devicePhotoEmptyMessage(access: DevicePhotoAccess): String = when (access) {
    DevicePhotoAccess.FULL -> "系统没有返回本机照片。云端相册可用「系统选片」打开。"
    DevicePhotoAccess.SELECTED -> "当前没有已授权的照片。可以重新选择授权范围，或使用系统选片。"
    DevicePhotoAccess.NONE -> "Moon 没有本机相册访问权限。也可以只选取要编辑的照片。"
}

internal data class PhotoPageSelection(val where: String, val parameters: Array<String>)

internal fun devicePhotoPageSelection(
    date: String, id: String, boundaryDate: Long?, boundaryId: Long, newer: Boolean, includeStart: Boolean
): PhotoPageSelection {
    val cmp = if (newer) ">" else "<"
    val idCmp = cmp + if (includeStart) "=" else ""
    return when {
        boundaryDate == null && newer ->
            PhotoPageSelection("($date IS NOT NULL OR ($date IS NULL AND $id $idCmp ?))", arrayOf(boundaryId.toString()))
        boundaryDate == null ->
            PhotoPageSelection("($date IS NULL AND $id $idCmp ?)", arrayOf(boundaryId.toString()))
        newer ->
            PhotoPageSelection("($date > ? OR ($date = ? AND $id $idCmp ?))",
                arrayOf(boundaryDate.toString(), boundaryDate.toString(), boundaryId.toString()))
        else ->
            PhotoPageSelection("($date < ? OR ($date = ? AND $id $idCmp ?) OR $date IS NULL)",
                arrayOf(boundaryDate.toString(), boundaryDate.toString(), boundaryId.toString()))
    }
}
