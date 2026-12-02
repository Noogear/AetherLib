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

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Locale;
import org.slf4j.Logger;

/**
 * Zero-hard-dependency {@link MethodHandle} bridge to Vault / VaultUnlocked {@code Economy}.
 */
public final class VaultEconomyBridge {

    private volatile boolean available;
    private @Nullable Object economyService;
    private @Nullable MethodHandle getBalanceHandle;
    private @Nullable MethodHandle hasHandle;
    private @Nullable MethodHandle withdrawPlayerHandle;
    private @Nullable MethodHandle depositPlayerHandle;
    private @Nullable MethodHandle formatHandle;
    private @Nullable MethodHandle transactionSuccessHandle;

    @SuppressWarnings({"rawtypes", "unchecked"})
    public boolean init(@Nullable Logger logger) {
        if (Bukkit.getServer() == null) {
            return false;
        }
        try {
            Class<?> economyClass = Class.forName("net.milkbowl.vault.economy.Economy");
            RegisteredServiceProvider<?> rsp = Bukkit.getServicesManager().getRegistration((Class) economyClass);
            if (rsp == null || rsp.getProvider() == null) {
                this.available = false;
                return false;
            }
            Object econ = rsp.getProvider();
            Class<?> responseClass = Class.forName("net.milkbowl.vault.economy.EconomyResponse");
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();

            this.getBalanceHandle = lookup.findVirtual(economyClass, "getBalance", MethodType.methodType(double.class, OfflinePlayer.class));
            this.hasHandle = lookup.findVirtual(economyClass, "has", MethodType.methodType(boolean.class, OfflinePlayer.class, double.class));
            this.withdrawPlayerHandle = lookup.findVirtual(economyClass, "withdrawPlayer", MethodType.methodType(responseClass, OfflinePlayer.class, double.class));
            this.depositPlayerHandle = lookup.findVirtual(economyClass, "depositPlayer", MethodType.methodType(responseClass, OfflinePlayer.class, double.class));
            this.formatHandle = lookup.findVirtual(economyClass, "format", MethodType.methodType(String.class, double.class));
            this.transactionSuccessHandle = lookup.findVirtual(responseClass, "transactionSuccess", MethodType.methodType(boolean.class));

            this.economyService = econ;
            this.available = true;
            if (logger != null) {
                logger.info("Connected to Vault Economy service.");
            }
            return true;
        } catch (Throwable ignored) {
            reset();
            return false;
        }
    }

    /**
     * Connects immediately if Vault Economy is already registered and listens dynamically to
     * {@link ServiceRegisterEvent} / {@link ServiceUnregisterEvent} so late-loading economy
     * providers are picked up automatically.
     */
    public AutoCloseable bindDynamic(Plugin plugin, @Nullable Logger logger) {
        init(logger);
        Listener listener = new Listener() {
            @EventHandler
            public void onServiceRegister(ServiceRegisterEvent event) {
                if ("net.milkbowl.vault.economy.Economy".equals(event.getProvider().getService().getName())) {
                    init(logger);
                }
            }

            @EventHandler
            public void onServiceUnregister(ServiceUnregisterEvent event) {
                if ("net.milkbowl.vault.economy.Economy".equals(event.getProvider().getService().getName())) {
                    if (!init(null)) {
                        reset();
                    }
                }
            }
        };
        if (Bukkit.getServer() != null) {
            Bukkit.getPluginManager().registerEvents(listener, plugin);
        }
        return () -> HandlerList.unregisterAll(listener);
    }

    public void reset() {
        this.available = false;
        this.economyService = null;
        this.getBalanceHandle = null;
        this.hasHandle = null;
        this.withdrawPlayerHandle = null;
        this.depositPlayerHandle = null;
        this.formatHandle = null;
        this.transactionSuccessHandle = null;
    }

    public boolean isAvailable() {
        return available && economyService != null;
    }

    public double getBalance(OfflinePlayer player) {
        if (!isAvailable() || getBalanceHandle == null) {
            return 0.0;
        }
        try {
            return (double) getBalanceHandle.invoke(economyService, player);
        } catch (Throwable ignored) {
            return 0.0;
        }
    }

    public boolean has(OfflinePlayer player, double amount) {
        if (amount <= 0.0) {
            return true;
        }
        if (!isAvailable() || hasHandle == null) {
            return false;
        }
        try {
            return (boolean) hasHandle.invoke(economyService, player, amount);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public boolean withdraw(OfflinePlayer player, double amount) {
        if (amount <= 0.0) {
            return true;
        }
        if (!isAvailable() || withdrawPlayerHandle == null || transactionSuccessHandle == null) {
            return false;
        }
        try {
            Object resp = withdrawPlayerHandle.invoke(economyService, player, amount);
            return resp != null && (boolean) transactionSuccessHandle.invoke(resp);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public boolean deposit(OfflinePlayer player, double amount) {
        if (amount <= 0.0) {
            return true;
        }
        if (!isAvailable() || depositPlayerHandle == null || transactionSuccessHandle == null) {
            return false;
        }
        try {
            Object resp = depositPlayerHandle.invoke(economyService, player, amount);
            return resp != null && (boolean) transactionSuccessHandle.invoke(resp);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public String format(double amount) {
        if (!isAvailable() || formatHandle == null) {
            return String.format(Locale.ROOT, "%.2f", amount);
        }
        try {
            Object formatted = formatHandle.invoke(economyService, amount);
            return formatted != null ? formatted.toString() : String.format(Locale.ROOT, "%.2f", amount);
        } catch (Throwable ignored) {
            return String.format(Locale.ROOT, "%.2f", amount);
        }
    }
}
