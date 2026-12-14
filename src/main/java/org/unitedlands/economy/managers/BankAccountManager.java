package org.unitedlands.economy.managers;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.bukkit.Bukkit;
import org.unitedlands.economy.classes.BankAccount;
import org.unitedlands.economy.classes.BankAccountHolder;
import org.unitedlands.economy.classes.config.UnitedEconomyConfig;
import org.unitedlands.economy.classes.config.UnitedEconomyConfig.CurrencyRecord;
import org.unitedlands.economy.utils.EconomyActivityLogger;
import org.unitedlands.utils.United;

public class BankAccountManager {

    private static final String LOG_NUMBER_FORMAT = "%.2f";

    private static BankAccountManager instance;
    
    public static BankAccountManager instance() {
        return instance;
    }

    private Map<UUID, BankAccountHolder> bankAccounts = new ConcurrentHashMap<>();

    public BankAccountManager() {
        instance = this;
    }

    public void loadDataFromDatabase() {
        CompletableFuture<List<BankAccountHolder>> accountHolderFuture = DatabaseManager.instance()
                .getBankAccountHolderService().loadAllAsync();
        CompletableFuture<List<BankAccount>> accountFuture = DatabaseManager.instance().getBankAccountService()
                .loadAllAsync();

        try {
            CompletableFuture
                    .allOf(accountHolderFuture, accountFuture)
                    .thenRun(() -> {
                        buildAccounts(accountHolderFuture.join(), accountFuture.join());
                    }).get();
        } catch (Exception ex) {
            United.logger().error("Initialization failed: " + ex.getMessage());
            throw new RuntimeException("App init failed", ex);
        }

    }

    private void buildAccounts(List<BankAccountHolder> loadedAccountHolders, List<BankAccount> loadedAccounts) {
        if (loadedAccountHolders.isEmpty() && !loadedAccounts.isEmpty())
            throw new IllegalStateException("Loaded " + loadedAccounts.size()
                    + " accounts but no account holders. Refusing to remove them as abandoned.");

        for (var accountHolder : loadedAccountHolders) {
            bankAccounts.put(accountHolder.getUuid(), accountHolder);
        }

        for (var account : loadedAccounts) {
            var holder = bankAccounts.get(account.getAccountHolderId());
            if (holder == null) {
                EconomyActivityLogger.log("Removing abandoned account for " + account.getAccountHolderId().toString());
                DatabaseManager.instance().getBankAccountService().deleteAsync(account);
                continue;
            }
            holder.addAccount(account);
        }
        United.logger().info("Loaded " + loadedAccounts.size() + " accounts for " + loadedAccountHolders.size() + " account holders.");
    }

    public Map<UUID, String> getUuidNameMap() {
        return bankAccounts.entrySet().stream()
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        entry -> entry.getValue().getName()));
    }

    public boolean createBankAccountHolder(UUID uuid, String name) {
        getOrCreateBankAccountHolder(uuid, name);
        return true;
    }

    public boolean renameBankAccountHolder(UUID uuid, String name) {
        // Name refresh is done autmatically during bank account holder retrieval
        getOrCreateBankAccountHolder(uuid, name);
        return true;
    }

    public void addBankAccountHolder(BankAccountHolder bankAccountHolder) {
        bankAccounts.put(bankAccountHolder.getUuid(), bankAccountHolder);
    }

    public BankAccountHolder getBankAccountHolder(UUID uuid) {
        return bankAccounts.get(uuid);
    }

    public Collection<BankAccountHolder> getBankAccountHolders() {
        return List.copyOf(bankAccounts.values());
    }

    // Necessary method to correct old and broken CMI UUID <-> name mismatches. Should not be used for anything else.
    public BankAccountHolder getBankAccountHolder(String name) {
        return bankAccounts.values().stream().filter(a -> name.equalsIgnoreCase(a.getName())).findFirst().orElse(null);
    }


    public BankAccount getOrCreateBankAccount(UUID uuid, String name, String worldName, String currencyKey) {

        worldName = validateWorld(worldName);

        var bankAccountHolder = getOrCreateBankAccountHolder(uuid, name);

        synchronized (bankAccountHolder) {
            var bankAccount = bankAccountHolder.getAccount(worldName, currencyKey);
            if (bankAccount == null) {
                bankAccount = new BankAccount(uuid, worldName, currencyKey);
                bankAccountHolder.addAccount(bankAccount);

                EconomyActivityLogger.log("Bank account created for UUID " + uuid.toString() + "(name: " + name + ")");

                DatabaseManager.instance().getBankAccountService().createAsync(bankAccount);
            }
            return bankAccount;
        }
    }

    public String getAccountHolderName(UUID uuid) {
        if (bankAccounts.containsKey(uuid))
            return bankAccounts.get(uuid).getName();
        return null;
    }

    // Balance

    public Map<CurrencyRecord, BigDecimal> getBalances(UUID uuid, String name, String worldName) {

        worldName = validateWorld(worldName);

        var balances = new HashMap<CurrencyRecord, BigDecimal>();
        var accountHolder = getOrCreateBankAccountHolder(uuid, name);
        for (var account : accountHolder.getAccounts(worldName)) {
            balances.put(UnitedEconomyConfig.get().currencies().get(account.getCurrencyKey()), account.getBalance());
        }
        return balances;
    }

    public BigDecimal getBalance(UUID uuid, String name, String worldName, String currencyKey) {
        var bankAccount = findBankAccount(uuid, name, worldName, currencyKey);
        if (bankAccount == null)
            return BigDecimal.ZERO;
        return bankAccount.getBalance();
    }

    // Has

    public boolean has(UUID uuid, String name, BigDecimal amount, String worldName, String currencyKey) {
        var bankAccount = findBankAccount(uuid, name, worldName, currencyKey);
        if (bankAccount == null)
            return BigDecimal.ZERO.compareTo(amount) >= 0;
        return bankAccount.hasAmount(amount);
    }

    // Deposit

    public BigDecimal deposit(UUID uuid, String name, BigDecimal amount, String worldName, String currencyKey) {

        worldName = validateWorld(worldName);

        if (currencyKey == null)
            currencyKey = UnitedEconomyConfig.get().defaultCurrency();

        var bankAccount = getOrCreateBankAccount(uuid, name, worldName, currencyKey);
        var newBalance = bankAccount.addAmount(amount);

        EconomyActivityLogger.log(uuid.toString() + " (" + name + ") RECEIVED " + String.format(LOG_NUMBER_FORMAT, amount) + " "
                + currencyKey + " (--> " + String.format(LOG_NUMBER_FORMAT, newBalance) + " " + currencyKey + ")");
        DatabaseManager.instance().getBankAccountService().updateAsync(bankAccount);

        sendNotification(uuid, "account-deposit", amount, newBalance, currencyKey);

        return newBalance;
    }

    // Withdraw

    public BigDecimal withdraw(UUID uuid, String name, BigDecimal amount, String worldName, String currencyKey) {
        return withdraw(uuid, name, amount, worldName, currencyKey, true);
    }

    public BigDecimal tryWithdraw(UUID uuid, String name, BigDecimal amount, String worldName, String currencyKey) {
        return withdraw(uuid, name, amount, worldName, currencyKey, false);
    }

    private BigDecimal withdraw(UUID uuid, String name, BigDecimal amount, String worldName, String currencyKey,
            boolean allowOverdraft) {

        worldName = validateWorld(worldName);

        if (currencyKey == null)
            currencyKey = UnitedEconomyConfig.get().defaultCurrency();

        var bankAccount = getOrCreateBankAccount(uuid, name, worldName, currencyKey);
        var newBalance = allowOverdraft ? bankAccount.removeAmount(amount) : bankAccount.tryRemoveAmount(amount);
        if (newBalance == null)
            return null;

        EconomyActivityLogger.log(uuid.toString() + " (" + name + ") LOST " + String.format(LOG_NUMBER_FORMAT, amount)
                + " " + currencyKey + " (--> " + String.format(LOG_NUMBER_FORMAT, newBalance) + " " + currencyKey + ")");
        DatabaseManager.instance().getBankAccountService().updateAsync(bankAccount);

        sendNotification(uuid, "account-withdraw", amount, newBalance, currencyKey);

        return newBalance;
    }

    // Withdraw

    public BigDecimal set(UUID uuid, String name, BigDecimal amount, String worldName, String currencyKey) {

        worldName = validateWorld(worldName);

        if (currencyKey == null)
            currencyKey = UnitedEconomyConfig.get().defaultCurrency();

        var bankAccount = getOrCreateBankAccount(uuid, name, worldName, currencyKey);
        var newBalance = bankAccount.setAmount(amount);

        EconomyActivityLogger.log(uuid.toString() + " (" + name + ") SET TO " + String.format(LOG_NUMBER_FORMAT, amount) + " "
                + currencyKey + " (--> " + String.format(LOG_NUMBER_FORMAT, newBalance) + " " + currencyKey + ")");
        DatabaseManager.instance().getBankAccountService().updateAsync(bankAccount);

        sendNotification(uuid, "account-set", amount, newBalance, currencyKey);

        return newBalance;
    }

    // Delete

    public boolean remove(UUID uuid) {
        var accountHolder = bankAccounts.remove(uuid);
        if (accountHolder == null)
            return true;

        for (var account : accountHolder.getAccounts()) {
            DatabaseManager.instance().getBankAccountService().deleteAsync(account);
        }
        DatabaseManager.instance().getBankAccountHolderService().deleteAsync(accountHolder);

        EconomyActivityLogger.log("Bank account holder " + uuid.toString() + " deleted");

        return true;
    }

    // Helpers

    private BankAccount findBankAccount(UUID uuid, String name, String worldName, String currencyKey) {
        if (!bankAccounts.containsKey(uuid))
            return null;
        return getOrCreateBankAccountHolder(uuid, name).getAccount(validateWorld(worldName), currencyKey);
    }

    private BankAccountHolder getOrCreateBankAccountHolder(UUID uuid, String name) {

        var bankAccountHolder = bankAccounts.get(uuid);
        if (bankAccountHolder == null) {
            var created = new BankAccountHolder(uuid, name);
            var existing = bankAccounts.putIfAbsent(uuid, created);
            if (existing != null) {
                bankAccountHolder = existing;
            } else {
                bankAccountHolder = created;

                EconomyActivityLogger.log("Account holder created for UUID " + uuid.toString() + "(name: " + name + ")");
                DatabaseManager.instance().getBankAccountHolderService().createAsync(bankAccountHolder);
            }
        }

        // Refresh names to keep them in sync with player data
        if (name != null) {
            if (!name.equals(bankAccountHolder.getName())) {
                EconomyActivityLogger.log("Updating account holder name for UUID " + uuid.toString() + "(old name: "
                        + bankAccountHolder.getName() + ", new name: " + name + ")");
                bankAccountHolder.setName(name);
                DatabaseManager.instance().getBankAccountHolderService().updateAsync(bankAccountHolder);
            }
        }

        return bankAccountHolder;
    }

    private void sendNotification(UUID uuid, String messageId, BigDecimal amount, BigDecimal balance, String currencyKey) {

        if (!UnitedEconomyConfig.get().notifyPlayers())
            return;
        
        var player = Bukkit.getPlayer(uuid);
        if (player != null && player.isOnline()) {
            var currency = UnitedEconomyConfig.get().currencies().get(currencyKey);
            United.messenger().send(player, messageId,
                    String.format(currency.format(), amount),
                    String.format(currency.format(), balance)
                );
        }
    }

    // Helpers

    private String validateWorld(String world)
    {
        if (world == null || !UnitedEconomyConfig.get().userPerWorldAccounts())
            return UnitedEconomyConfig.get().defaultWorldName();

        return world;
    }

    public CurrencyRecord getDefaultCurrency() {
        return UnitedEconomyConfig.get().currencies().get(UnitedEconomyConfig.get().defaultCurrency());
    }

}
