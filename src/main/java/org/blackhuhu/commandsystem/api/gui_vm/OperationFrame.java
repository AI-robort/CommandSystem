package org.blackhuhu.commandsystem.api.gui_vm;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

/** 一次界面操作。输入和对应的键由同一个帧携带，交给目标渲染层。 */
public interface OperationFrame {
    /** 本次操作的键，供渲染层匹配需要响应的操作。 */
    String getKey();

    /** 本次操作携带的输入数据，具体字段由操作键对应的规则约定。 */
    DataObject getData();
}
