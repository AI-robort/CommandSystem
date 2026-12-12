package org.blackhuhu.commandsystem.subsystem.database.lua_code_library;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.file_web.ImportWebNode;
import org.blackhuhu.commandsystem.api.database.file_web.detail_file.LuaFileDetail;
import org.blackhuhu.commandsystem.api.database.lua_code_library.*;
import org.blackhuhu.commandsystem.subsystem.backend.lua.LuaImage;

import java.io.IOException;
import java.util.Optional;

/** 页和模板身份稳定。当前执行资源随整批发布切换，历史资源只由在途帧持有。 */
public final class LuaCodePageImpl implements LuaCodePage {
    final LuaCodeLibraryImpl library;
    final String path;
    final DirtyMarkTransfer dirty = new DirtyMarkTransfer();
    final LuaInstance template = new Template();
    ImportWebNode<LuaFileDetail> node;
    LuaImage current;
    int holds;
    int refs;
    volatile Throwable error;
    // 同一发布批次的父页、子页共享失败标记，任一相关文件修正后才重新尝试编译。
    DirtyMarkTransfer failedBatch;

    boolean needsUpdate() {
        return dirty.isDirty() || error != null && (failedBatch == null || failedBatch.isDirty());
    }

    LuaCodePageImpl(LuaCodeLibraryImpl library, ImportWebNode<LuaFileDetail> node) {
        this.library = library;
        this.path = node.path();
        this.node = node;
    }

    @Override public LuaCodeLibraryImpl library() { return library; }
    @Override public String path() { return path; }
    @Override public LuaInstance compiled() { return template; }
    @Override public LuaRef instantiate() throws IOException { return library.instantiate(this); }
    @Override public LuaCodeLibrary.UpdateResult checkUpdate() { return library.refresh(this); }
    @Override public Optional<Throwable> updateError() { return Optional.ofNullable(error); }

    private final class Template implements LuaInstance {
        @Override public LuaCodePage page() { return LuaCodePageImpl.this; }
        @Override public Version version() {
            return library.read(() -> {
                if (current == null) throw new IllegalStateException("代码页未发布或已回收 " + path);
                return current.version();
            });
        }
    }
}
