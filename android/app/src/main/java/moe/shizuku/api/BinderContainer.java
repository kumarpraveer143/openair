// From Shizuku-API, Copyright (c) 2021 RikkaW, MIT License. See THIRD_PARTY_NOTICES.txt.
// Shizuku sends an object of exactly this name, so it cannot be called anything else.
package moe.shizuku.api;

import android.os.IBinder;
import android.os.Parcel;
import android.os.Parcelable;

public class BinderContainer implements Parcelable {
    public final IBinder binder;

    public BinderContainer(IBinder binder) { this.binder = binder; }

    @Override public int describeContents() { return 0; }
    @Override public void writeToParcel(Parcel out, int flags) { out.writeStrongBinder(binder); }

    public static final Creator<BinderContainer> CREATOR = new Creator<BinderContainer>() {
        @Override public BinderContainer createFromParcel(Parcel in) { return new BinderContainer(in.readStrongBinder()); }
        @Override public BinderContainer[] newArray(int size) { return new BinderContainer[size]; }
    };
}
