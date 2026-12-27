package dev.fast.files;
import android.os.ParcelFileDescriptor;
interface IRestricted {
 void destroy() = 16777114;
 ParcelFileDescriptor read(String path, boolean directory) = 1;
}
