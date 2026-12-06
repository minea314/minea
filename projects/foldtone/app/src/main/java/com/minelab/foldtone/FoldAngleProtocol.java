package com.minelab.foldtone;

import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

/** Fixed typed Binder protocol. It accepts no commands, file paths or log text. */
public final class FoldAngleProtocol {
    public static final String DESCRIPTOR = "com.minelab.foldtone.FoldAngleUserService.v1";
    public static final int VERSION = 1;
    public static final int START = IBinder.FIRST_CALL_TRANSACTION;
    public static final int READ = IBinder.FIRST_CALL_TRANSACTION + 1;
    public static final int STOP = IBinder.FIRST_CALL_TRANSACTION + 2;
    public static final int SHIZUKU_DESTROY = 16777115;

    private FoldAngleProtocol() { }

    public static void start(IBinder remote, IBinder clientLife) throws RemoteException {
        Parcel input = Parcel.obtain(), output = Parcel.obtain();
        try {
            input.writeInterfaceToken(DESCRIPTOR);
            input.writeStrongBinder(clientLife);
            if (!remote.transact(START, input, output, 0)) throw new RemoteException("unsupported hinge protocol");
            output.readException();
            if (output.readInt() != VERSION || output.dataAvail() != 0) throw new RemoteException("hinge protocol version");
        } finally { input.recycle(); output.recycle(); }
    }

    public static FoldAngleState read(IBinder remote) throws RemoteException {
        Parcel input = Parcel.obtain(), output = Parcel.obtain();
        try {
            input.writeInterfaceToken(DESCRIPTOR);
            if (!remote.transact(READ, input, output, 0)) throw new RemoteException("unsupported hinge protocol");
            output.readException();
            if (output.readInt() != VERSION) throw new RemoteException("hinge protocol version");
            int running = output.readInt(), hasAngle = output.readInt();
            FoldAngleState state = new FoldAngleState(running == 1, hasAngle == 1,
                output.readDouble(), output.readInt(), output.readInt(), output.readLong());
            if ((running != 0 && running != 1) || (hasAngle != 0 && hasAngle != 1)
                || output.dataAvail() != 0 || !state.isValid()) throw new RemoteException("invalid hinge state");
            return state;
        } finally { input.recycle(); output.recycle(); }
    }

    public static void stop(IBinder remote) {
        if (remote == null) return;
        Parcel input = Parcel.obtain();
        try {
            input.writeInterfaceToken(DESCRIPTOR);
            remote.transact(STOP, input, null, IBinder.FLAG_ONEWAY);
        } catch (RemoteException | RuntimeException ignored) {
        } finally { input.recycle(); }
    }

    static void writeState(Parcel output, FoldAngleState state) {
        output.writeNoException();
        output.writeInt(VERSION);
        output.writeInt(state.running ? 1 : 0);
        output.writeInt(state.hasAngle ? 1 : 0);
        output.writeDouble(state.angle);
        output.writeInt(state.source);
        output.writeInt(state.status);
        output.writeLong(state.count);
    }
}
