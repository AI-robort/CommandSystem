package org.blackhuhu.commandsystem.database.identity;

import org.blackhuhu.commandsystem.api.database.identity.DatabaseIdentity;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** 签发者和会话按对象身份核对，公开字段相同不能替代原证。 */
public final class DatabaseIdentityImpl implements DatabaseIdentity {
    private final Object issuer, session, scope;
    private final Side side;
    private final UUID player, account;
    private final BooleanSupplier valid;

    public DatabaseIdentityImpl(Object issuer, Object session, Side side, UUID player, UUID account,
                                BooleanSupplier valid) {
        this(issuer, session, side, player, account, valid, null);
    }

    private DatabaseIdentityImpl(Object issuer, Object session, Side side, UUID player, UUID account,
                                 BooleanSupplier valid, Object scope) {
        this.issuer = Objects.requireNonNull(issuer);
        this.session = Objects.requireNonNull(session);
        this.side = side;
        this.player = player;
        this.account = account;
        this.valid = valid;
        this.scope = scope;
    }

    /** 只允许从原绑定收窄到一个宿主、界面或连接。 */
    public DatabaseIdentityImpl restrict(Object scope, BooleanSupplier live) {
        if (this.scope != null) throw new SecurityException("身份证已有访问范围");
        return new DatabaseIdentityImpl(issuer, session, side, player, account,
                () -> valid.getAsBoolean() && live.getAsBoolean(), Objects.requireNonNull(scope));
    }

    @Override public Side side() { return side; }
    @Override public Optional<UUID> playerId() { return Optional.ofNullable(player); }
    @Override public Optional<UUID> accountId() { return Optional.ofNullable(account); }

    public boolean live() { return valid.getAsBoolean(); }

    public boolean sameBinding(DatabaseIdentityImpl other) {
        return other != null && issuer == other.issuer && session == other.session && side == other.side
                && Objects.equals(player, other.player) && Objects.equals(account, other.account)
                && live() && other.live();
    }

    public boolean allows(DatabaseIdentityImpl current) {
        return sameBinding(current) && (scope == null || scope == current.scope);
    }
}
