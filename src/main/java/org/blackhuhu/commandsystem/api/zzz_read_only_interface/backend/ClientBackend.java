package org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend;

import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;

import java.util.concurrent.CompletionStage;

public interface ClientBackend extends BackendRegistry {



    CompletionStage<DataObject> function(CallIdentity identity, String command_input);

}
