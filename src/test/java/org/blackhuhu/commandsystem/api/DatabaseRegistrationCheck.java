package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.database.handle.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.registry.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.AutoRegistry.VersionedRegistryHandler;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Map;
import java.util.Set;

import static org.blackhuhu.commandsystem.api.DatabaseCheck.*;

/** 同名工厂和句柄分别选版，两个逻辑端的胜出句柄各自组合两个存储。 */
final class DatabaseRegistrationCheck {
    @Version("3.9") @RegisterDatabase("stock")
    static class OldStock extends Profile {}

    @Version("3.10") @RegisterDatabase("stock")
    static class Stock extends Profile {}

    @Version("1") @RegisterDatabase("prices")
    static class Prices extends Profile {}

    @Version("1.10") @RegisterDataHandle("stock")
    static class StockHandle {
        static DataHandle getHandle(DataTable table, String key, DataObject request) {
            check(key.equals("stock"), "没有传入原句柄键");
            return issue(table, "quantity");
        }
    }

    @Version("2") @RegisterDataHandle(value = "stock", side = Side.SERVER)
    static class ServerStockHandle {
        static DataHandle getHandle(DataTable table, DataObject request) {
            return issue(table, "available");
        }
    }

    // 低版本和等价版本都排在胜出声明之后，不能覆盖它，也不应解析这些类的方法。
    @Version("1.9") @RegisterDataHandle("stock")
    static class OldHandle {}

    @Version("1.10.0") @RegisterDataHandle("stock")
    static class EqualHandle {}

    static void scan(Map<String, VersionedRegistryHandler> rules) throws Exception {
        RegistryScan.scan(VersionRegistrationCheck.read(OldStock.class, StockHandle.class, Prices.class),
                Dist.CLIENT, "base", rules);
        RegistryScan.scan(VersionRegistrationCheck.read(ServerStockHandle.class, Stock.class, OldHandle.class,
                EqualHandle.class), Dist.CLIENT, "addon", rules);
    }

    private static DataHandle issue(DataTable table, String stockKey) {
        // 按两个版本共同提供的契约取桥，无需知道最后选中了哪个工厂。
        var stock = table.bridges("stock", Profile.class);
        var prices = table.bridges("prices", Prices.class);
        return table.handle(Map.of(
                stockKey, stock.wrap(Profile::read, () -> true),
                "price", prices.wrap(Prices::read, () -> true)));
    }

    static void run() throws Exception {
        var client = ClientManager.getInstance();
        var server = ServerAccountManager.getInstance();
        verify(client.getPlayerAccount(), client.call("stock", null), "quantity");
        verify(server.getSystemAccount(), server.call(new CallIdentity.SystemIdentity() {}, "stock", null), "available");
        System.out.println("DatabaseRegistrationCheck passed");
    }

    private static void verify(DataTable table, DataHandle handle, String stockKey) throws Exception {
        var bridges = handle.getBridges();
        check(bridges.keySet().equals(Set.of(stockKey, "price")), "同键句柄未按逻辑端独立选版");
        check(table.getInstance().stream().noneMatch(s -> s instanceof OldStock || s instanceof Stock || s instanceof Prices),
                "签发不应加载任一存储");
        await(table.update("stock", object("name", "12")));
        await(table.update("prices", object("name", "5")));
        var stock = bridges.get(stockKey);
        var price = bridges.get("price");
        await(stock.prepare());
        check(table.getInstance().stream().anyMatch(Stock.class::isInstance)
                && table.getInstance().stream().noneMatch(Prices.class::isInstance), "预加载应只创建胜出的库存存储");
        check(text(await(handle.get(stockKey, null)), "name").equals("12")
                && text(await(handle.get("price", null)), "name").equals("5"), "两个桥应分别返回自己所绑定的数据");
        check(!stock.getDirtyMark().getAsBoolean() && !price.getDirtyMark().getAsBoolean(), "读取后各桥应分别置净");
        table.markDirty("stock");
        check(stock.getDirtyMark().getAsBoolean() && !price.getDirtyMark().getAsBoolean(), "库存置脏不应影响价格桥");
    }
}
