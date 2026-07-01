package com.sync.common.protocol;

import lombok.Data;

@Data
public class ActionMessage {
    private String sessionId;
    private ActionType type;
    private double x;         // relative coordinate 0~1
    private double y;
    private double x2;        // SWIPE endpoint
    private double y2;
    private int duration;     // LONG_PRESS/SWIPE duration ms
    private int keyCode;      // KEY_EVENT
    private String text;      // INPUT_EVENT
    private long ts;
    /** When true, DirectDispatchService sends this action only to the master device. */
    private boolean masterOnly;
    /** When true, DirectDispatchService sends this action only to slave devices. */
    private boolean slaveOnly;
}
