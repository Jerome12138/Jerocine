package com.jerocine.player;

/**
 * 直播页 UI 状态（纯状态机，无 Android 依赖）。
 *
 * <p>两态：画面态（PLAYING）/ 浮层态（OVERLAY）。浮层态下持有当前焦点列（默认频道列，
 * 2026-12-04 起不记忆上次所在列）与大字频道号 OSD 的显隐/内容。三列：源 / 频道 / 指南。
 */
public final class LiveUiState {

    public enum State { PLAYING, OVERLAY }

    public enum Column { SRC, CHANNELS, GUIDE }

    private State state = State.PLAYING;
    private Column currentColumn = Column.CHANNELS;
    private boolean osdVisible;
    private int osdChannelNumber;
    private String osdChannelName = "";

    public State state() { return state; }
    public Column currentColumn() { return currentColumn; }
    public boolean osdVisible() { return osdVisible; }
    public int osdChannelNumber() { return osdChannelNumber; }
    public String osdChannelName() { return osdChannelName; }

    /** 打开浮层：默认落频道列、聚焦当前频道行。 */
    public void openOverlay() {
        state = State.OVERLAY;
        currentColumn = Column.CHANNELS;
    }

    public void closeOverlay() { state = State.PLAYING; }

    public void setCurrentColumn(Column c) {
        if (c != null) currentColumn = c;
    }

    /** 大字频道号 OSD：切台/换源时显示内容，不影响浮层态。 */
    public void showChannelOsd(int channelNumber, String channelName) {
        osdVisible = true;
        osdChannelNumber = channelNumber;
        osdChannelName = channelName == null ? "" : channelName;
    }

    public void hideOsd() { osdVisible = false; }
}
