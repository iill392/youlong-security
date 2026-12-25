// 业务逻辑
package com.youlong.hd.shield;

import android.content.Context;


public interface ShieldAdapter {

    String id();

    ShieldCapability probe(Context context);

    boolean apply(Context context, ShieldCapability capability);

    boolean restore(Context context);

    boolean health(Context context);

    
    boolean deployCore(Context context, ShieldCapability capability);

    
    boolean undeployCore(Context context);
}
