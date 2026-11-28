// Test plumbing for the map package: the iOS tests' synthetic origin and a stand-in Bitmap (the
// android.jar stubs can't create one, and the annotation models only carry it around).

package uz.yarrow.map_sdk.map

import android.graphics.Bitmap
import uz.yarrow.map_sdk.model.Coordinate

/** Guliston, inside the area the backend covers (iOS `SyntheticRoute.origin`). */
internal val syntheticOrigin = Coordinate(latitude = 40.4995, longitude = 68.7813)

/**
 * A Bitmap instance for models that hold one (iOS `UIImage()`). Allocated without running a
 * constructor: the unit-test android.jar has no working Bitmap factory, and nothing here draws it.
 */
internal fun placeholderBitmap(): Bitmap {
    val unsafeClass = Class.forName("sun.misc.Unsafe")
    val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
    val unsafe = field.get(null)
    val allocate = unsafeClass.getMethod("allocateInstance", Class::class.java)
    return allocate.invoke(unsafe, Bitmap::class.java) as Bitmap
}

/** A closed square ring, [meters] from the center to each side. */
internal fun square(around: Coordinate, meters: Double): List<Coordinate> {
    val north = around.destination(meters, 0.0).latitude
    val south = around.destination(meters, 180.0).latitude
    val east = around.destination(meters, 90.0).longitude
    val west = around.destination(meters, 270.0).longitude
    val corners = listOf(
        Coordinate(north, west), Coordinate(north, east),
        Coordinate(south, east), Coordinate(south, west),
    )
    return corners + corners[0]
}
