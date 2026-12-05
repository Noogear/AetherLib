package com.aether.hook.economy;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServiceRegisterEvent;
import org.bukkit.event.server.ServiceUnregisterEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Optional bridge to the Vault and VaultUnlocked legacy Economy interface. */
public final class VaultEconomyBridge {
    public static final String ECONOMY_CLASS = "net.milkbowl.vault.economy.Economy";
    public static final String DIRECT_PROXY_CLASS = "com.aether.sky.addon.bank.proxy.DirectVaultEconomyProxy";
    private static final Class<?> TICK_THREAD_CLASS = findTickThreadClass();
    private final java.util.Set<WalletDeposit> queuedDeposits = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private record Backend(Object provider, String plugin, MethodHandle balance, MethodHandle has,
                           MethodHandle withdraw, MethodHandle deposit, MethodHandle format, MethodHandle success,
                           @Nullable MethodHandle locatedDeposit, @Nullable MethodHandle asyncLocatedDeposit,
                           @Nullable MethodHandle refundableWithdraw) {}

    private static final Object[] WALLET_LOCKS = new Object[64];
    static {
        java.util.Arrays.setAll(WALLET_LOCKS, index -> new Object());
    }

    private volatile @Nullable Backend backend;
    private volatile boolean allowOverdraft;
    private volatile @Nullable Logger logger;

    public VaultEconomyBridge allowOverdraft(boolean allow) {
        allowOverdraft = allow;
        return this;
    }

    public boolean init(@Nullable Logger logger) {
        return initIgnoring(provider -> false, logger);
    }

    public synchronized boolean initIgnoring(Predicate<Object> ignoreProvider, @Nullable Logger logger) {
        if (logger != null) this.logger = logger;
        if (Bukkit.getServer() == null) return false;
        try {
            Class<?> economy = Class.forName(ECONOMY_CLASS);
            var registration = Bukkit.getServicesManager().getRegistrations(economy).stream()
                    .filter(entry -> !ignoreProvider.test(entry.getProvider()))
                    .max(java.util.Comparator.comparing(RegisteredServiceProvider::getPriority))
                    .orElse(null);
            if (registration == null) {
                backend = null;
                return false;
            }
            Object provider = registration.getProvider();
            Backend previous = backend;
            if (previous != null && previous.provider() == provider) return true;
            Class<?> response = Class.forName("net.milkbowl.vault.economy.EconomyResponse", true, economy.getClassLoader());
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            backend = new Backend(provider, registration.getPlugin().getName(),
                    lookup.findVirtual(economy, "getBalance", MethodType.methodType(double.class, OfflinePlayer.class))
                            .asType(MethodType.methodType(double.class, Object.class, OfflinePlayer.class)),
                    lookup.findVirtual(economy, "has", MethodType.methodType(boolean.class, OfflinePlayer.class, double.class))
                            .asType(MethodType.methodType(boolean.class, Object.class, OfflinePlayer.class, double.class)),
                    transaction(lookup, economy, response, "withdrawPlayer"),
                    transaction(lookup, economy, response, "depositPlayer"),
                    lookup.findVirtual(economy, "format", MethodType.methodType(String.class, double.class))
                            .asType(MethodType.methodType(String.class, Object.class, double.class)),
                    lookup.findVirtual(response, "transactionSuccess", MethodType.methodType(boolean.class))
                            .asType(MethodType.methodType(boolean.class, Object.class)),
                    proxyOperation(provider, lookup, "depositAt", locatedType(boolean.class)),
                    proxyOperation(provider, lookup, "depositAtAsync", locatedType(CompletableFuture.class)),
                    proxyOperation(provider, lookup, "withdrawRefundable", MethodType.methodType(BooleanSupplier.class, OfflinePlayer.class, double.class)));
            if (logger != null) logger.info("Connected to Vault economy provider {}.", registration.getPlugin().getName());
            return true;
        } catch (ClassNotFoundException ex) {
            if (logger != null) logger.debug("Vault economy API class unavailable: {}", ex.getMessage());
        } catch (ReflectiveOperationException | LinkageError ex) {
            if (logger != null) logger.warn("Incompatible Vault economy API", ex);
        }
        backend = null;
        return false;
    }

    private static MethodHandle transaction(MethodHandles.Lookup lookup, Class<?> economy, Class<?> response, String name)
            throws ReflectiveOperationException {
        return lookup.findVirtual(economy, name, MethodType.methodType(response, OfflinePlayer.class, double.class))
                .asType(MethodType.methodType(Object.class, Object.class, OfflinePlayer.class, double.class));
    }

    private static MethodType locatedType(Class<?> result) {
        return MethodType.methodType(result, OfflinePlayer.class, double.class, String.class, int.class, int.class, String.class);
    }

    private static @Nullable MethodHandle proxyOperation(Object provider, MethodHandles.Lookup lookup, String name, MethodType type)
            throws IllegalAccessException {
        if (!provider.getClass().getName().equals(DIRECT_PROXY_CLASS)) return null;
        try {
            return lookup.findVirtual(provider.getClass(), name, type).bindTo(provider);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    public boolean hasLocatedDeposit() {
        Backend current = backend;
        return current != null && current.asyncLocatedDeposit() != null;
    }

    public CompletableFuture<Boolean> depositAtAsync(Plugin schedulerOwner, OfflinePlayer player, double amount,
                                                     String world, int x, int z, String plugin) {
        if (!Double.isFinite(amount) || amount < 0) return CompletableFuture.completedFuture(false);
        Backend current = backend;
        if (amount == 0 || current == null) return CompletableFuture.completedFuture(amount == 0);
        if (current.asyncLocatedDeposit() != null) {
            try {
                @SuppressWarnings("unchecked")
                var result = (CompletableFuture<Boolean>) current.asyncLocatedDeposit().invokeExact(player, amount, world, x, z, plugin);
                return result;
            } catch (Throwable ex) {
                logFailure("async coordinate deposit", ex);
                return CompletableFuture.completedFuture(false);
            }
        }
        if (Bukkit.getServer() == null || schedulerOwner == null || !schedulerOwner.isEnabled()) {
            return CompletableFuture.completedFuture(false);
        }
        if (Bukkit.isPrimaryThread() || Bukkit.isGlobalTickThread()
                || TICK_THREAD_CLASS != null && TICK_THREAD_CLASS.isInstance(Thread.currentThread())) {
            return CompletableFuture.completedFuture(transact(current, player, amount, false));
        }
        var pending = new WalletDeposit();
        queuedDeposits.add(pending);
        pending.result.whenComplete((value, error) -> queuedDeposits.remove(pending));
        if (backend != current || !schedulerOwner.isEnabled()) {
            pending.abort();
            return pending.result;
        }
        try {
            Bukkit.getGlobalRegionScheduler().run(schedulerOwner, task -> {
                if (!pending.claimed.compareAndSet(false, true)) return;
                try {
                    pending.result.complete(backend == current && transact(current, player, amount, false));
                } catch (Throwable ex) {
                    pending.result.completeExceptionally(ex);
                }
            });
            if (!pending.result.isDone()) {
                var timeout = Bukkit.getAsyncScheduler().runDelayed(schedulerOwner, task -> pending.abort(), 5, TimeUnit.SECONDS);
                pending.result.whenComplete((value, error) -> timeout.cancel());
            }
        } catch (RuntimeException ex) {
            pending.abort();
            logFailure("wallet deposit scheduling", ex);
        }
        return pending.result;
    }

    private static final class WalletDeposit {
        final AtomicBoolean claimed = new AtomicBoolean();
        final CompletableFuture<Boolean> result = new CompletableFuture<>() {
            @Override public boolean cancel(boolean mayInterruptIfRunning) {
                return claimed.compareAndSet(false, true) && super.cancel(false);
            }
        };

        void abort() {
            if (claimed.compareAndSet(false, true)) result.complete(false);
        }
    }

    private static Class<?> findTickThreadClass() {
        ClassLoader loader = Bukkit.getServer() == null ? VaultEconomyBridge.class.getClassLoader()
                : Bukkit.getServer().getClass().getClassLoader();
        for (String name : new String[]{"ca.spottedleaf.moonrise.common.util.TickThread", "io.papermc.paper.util.TickThread",
                "io.papermc.paper.threadedregions.TickThread"}) {
            try {
                return Class.forName(name, false, loader);
            } catch (ClassNotFoundException ignored) {
                // Try the other Paper/Folia package.
            }
        }
        return null;
    }

    /** Returns a one-use refund against the exact provider or split that accepted the withdrawal. */
    public @Nullable BooleanSupplier withdrawRefundable(OfflinePlayer player, double amount) {
        if (!Double.isFinite(amount) || amount < 0) return null;
        if (amount == 0) return () -> true;
        Backend current = backend;
        if (current == null) return null;
        try {
            BooleanSupplier refund = current.refundableWithdraw() != null
                    ? (BooleanSupplier) current.refundableWithdraw().invokeExact(player, amount)
                    : withdraw(current, player, amount) ? () -> transact(current, player, amount, false) : null;
            if (refund == null) return null;
            var used = new AtomicBoolean();
            return () -> used.compareAndSet(false, true) && refund.getAsBoolean();
        } catch (Throwable ex) {
            logFailure("refundable withdrawal", ex);
            return null;
        }
    }

    public boolean depositAt(OfflinePlayer player, double amount, String world, int x, int z, String plugin) {
        if (!Double.isFinite(amount) || amount < 0) return false;
        if (amount == 0) return true;
        Backend current = backend;
        if (current == null || current.locatedDeposit() == null) return deposit(player, amount);
        try {
            return (boolean) current.locatedDeposit().invokeExact(player, amount, world, x, z, plugin);
        } catch (Throwable ex) {
            logFailure("coordinate deposit", ex);
            return false;
        }
    }

    public AutoCloseable bindDynamic(Plugin plugin, @Nullable Logger logger) {
        return bindDynamic(plugin, provider -> false, logger);
    }

    public AutoCloseable bindDynamic(Plugin plugin, Predicate<Object> ignoreProvider, @Nullable Logger logger) {
        initIgnoring(ignoreProvider, logger);
        Listener listener = new Listener() {
            @EventHandler
            public void onServiceRegister(ServiceRegisterEvent event) {
                if (ECONOMY_CLASS.equals(event.getProvider().getService().getName())) initIgnoring(ignoreProvider, logger);
            }

            @EventHandler
            public void onServiceUnregister(ServiceUnregisterEvent event) {
                if (ECONOMY_CLASS.equals(event.getProvider().getService().getName())) initIgnoring(ignoreProvider, logger);
            }
        };
        if (Bukkit.getServer() != null) Bukkit.getPluginManager().registerEvents(listener, plugin);
        return () -> {
            HandlerList.unregisterAll(listener);
            reset();
        };
    }

    public synchronized void reset() {
        backend = null;
        queuedDeposits.forEach(WalletDeposit::abort);
    }

    public @Nullable Object rawProvider() {
        Backend current = backend;
        return current == null ? null : current.provider();
    }

    public String providerPluginName() {
        Backend current = backend;
        return current == null ? "NONE" : current.plugin();
    }

    public boolean isAvailable() { return backend != null; }

    public double getBalance(OfflinePlayer player) {
        Backend current = backend;
        if (current == null) return 0;
        try {
            return (double) current.balance().invokeExact(current.provider(), player);
        } catch (Throwable ex) {
            logFailure("getBalance", ex);
            return 0;
        }
    }

    public boolean has(OfflinePlayer player, double amount) {
        Backend current = backend;
        if (!Double.isFinite(amount) || amount < 0) return false;
        if (amount == 0) return true;
        if (current == null) return false;
        try {
            return hasFunds(current, player, amount);
        } catch (Throwable ex) {
            logFailure("has", ex);
            return false;
        }
    }

    public boolean withdraw(OfflinePlayer player, double amount) {
        Backend current = backend;
        if (!Double.isFinite(amount) || amount < 0) return false;
        return amount == 0 || current != null && withdraw(current, player, amount);
    }

    public boolean deposit(OfflinePlayer player, double amount) {
        Backend current = backend;
        if (!Double.isFinite(amount) || amount < 0) return false;
        return amount == 0 || current != null && transact(current, player, amount, false);
    }

    private boolean hasFunds(Backend current, OfflinePlayer player, double amount) throws Throwable {
        if (!allowOverdraft && current.refundableWithdraw() == null) {
            double balance = (double) current.balance().invokeExact(current.provider(), player);
            if (!Double.isFinite(balance) || balance < amount) return false;
        }
        return (boolean) current.has().invokeExact(current.provider(), player, amount);
    }

    private boolean withdraw(Backend current, OfflinePlayer player, double amount) {
        if (current.refundableWithdraw() != null) return transact(current, player, amount, true);
        synchronized (WALLET_LOCKS[player.getUniqueId().hashCode() & (WALLET_LOCKS.length - 1)]) {
            try {
                return (allowOverdraft || hasFunds(current, player, amount))
                        && transact(current, player, amount, true);
            } catch (Throwable ex) {
                logFailure("withdraw", ex);
                return false;
            }
        }
    }

    private boolean transact(Backend current, OfflinePlayer player, double amount, boolean withdraw) {
        try {
            MethodHandle handle = withdraw ? current.withdraw() : current.deposit();
            Object response = (Object) handle.invokeExact(current.provider(), player, amount);
            return response != null && (boolean) current.success().invokeExact(response);
        } catch (Throwable ex) {
            logFailure(withdraw ? "withdraw" : "deposit", ex);
            return false;
        }
    }

    public String format(double amount) {
        Backend current = backend;
        if (current != null) {
            try {
                String result = (String) current.format().invokeExact(current.provider(), amount);
                if (result != null) return result;
            } catch (Throwable ex) {
                logFailure("format", ex);
            }
        }
        return String.format(Locale.ROOT, "%.2f", amount);
    }

    private void logFailure(String operation, Throwable ex) {
        if (ex instanceof Error error && !(error instanceof LinkageError)) throw error;
        Logger log = logger;
        if (log != null) log.warn("Vault economy operation failed: " + operation, ex);
    }
}
