package org.unitedlands.economy.commands.handlers;

import java.io.File;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.command.CommandSender;
import org.unitedlands.annotations.UnitedSubCommand;
import org.unitedlands.economy.UnitedEconomy;
import org.unitedlands.economy.classes.BankAccount;
import org.unitedlands.economy.classes.BankAccountHolder;
import org.unitedlands.economy.classes.config.UnitedEconomyConfig;
import org.unitedlands.economy.commands.CmdMoney;
import org.unitedlands.economy.managers.BankAccountManager;
import org.unitedlands.economy.managers.DatabaseManager;
import org.unitedlands.registrars.command.UnitedCommandExecutor;
import org.unitedlands.utils.United;

@UnitedSubCommand(parent = CmdMoney.class, name = "convert", usage = "/ulm convert")

public class CmdConvert implements UnitedCommandExecutor {

    @Override
    public void handleCommand(CommandSender sender, String[] args) {
        var path = File.separator + "import" + File.separator + "cmi-bals.csv";
        var file = new File(UnitedEconomy.instance().getDataFolder(), path);

        if (!file.exists()) {
            United.logger().error("Import file not found, must be /import/cmi-bals.csv");
            return;
        }
        try {

            Map<UUID, BankAccountHolder> accountHoldersToCreate = new HashMap<>();
            Map<UUID, BankAccount> accountsToCreate = new HashMap<>();
            Map<UUID, BankAccount> accountsToUpdate = new HashMap<>();

            var lines = Files.readAllLines(file.toPath());

            var counter = 1;
            for (var line : lines) {

                var split = line.split(";");
                if (split.length != 3) {
                    United.logger().warning("Wrong number if columns in line " + counter);
                    continue;
                }

                var uuid = UUID.fromString(split[0]);
                var username = split[1];
                username = username.replace("town-", "").replace("nation-", "");

                var bal = 0d;
                try {
                    bal = Double.parseDouble(split[2].replace(",", "."));
                } catch (Exception ex) {
                    United.logger().warning("Wrong number format for balance in line " + counter);
                    continue;
                }

                if (bal == 0d)
                    continue;

                var existingAccountHolder = BankAccountManager.instance().getBankAccountHolder(uuid);
                if (existingAccountHolder == null) {
                    var accountHolder = new BankAccountHolder(uuid, username);
                    var account = new BankAccount(uuid, UnitedEconomyConfig.get().defaultWorldName(),
                            UnitedEconomyConfig.get().defaultCurrency());
                    account.setAmount(BigDecimal.valueOf(bal));
                    accountHolder.addAccount(account);

                    accountHoldersToCreate.put(uuid, accountHolder);
                    accountsToCreate.put(uuid, account);

                    BankAccountManager.instance().addBankAccountHolder(accountHolder);
                } else {
                    var account = existingAccountHolder.getAccount(UnitedEconomyConfig.get().defaultWorldName(),
                            UnitedEconomyConfig.get().defaultCurrency());
                    if (account != null) {
                        account.setAmount(BigDecimal.valueOf(bal));
                        accountsToUpdate.put(uuid, account);
                    } else {
                        account = new BankAccount(uuid, UnitedEconomyConfig.get().defaultWorldName(),
                                UnitedEconomyConfig.get().defaultCurrency());
                        account.setAmount(BigDecimal.valueOf(bal));
                        existingAccountHolder.addAccount(account);
                        accountsToCreate.put(uuid, account);
                    }

                }

                counter++;
            }

            DatabaseManager.instance().getBankAccountHolderService().createAllAsync(accountHoldersToCreate.values())
                    .thenRun(() -> {
                        United.logger().info("Imported " + accountHoldersToCreate.size() + " account holders.");
                        DatabaseManager.instance().getBankAccountService().createAllAsync(accountsToCreate.values())
                                .thenRun(() -> {
                                    United.logger().info("Imported " + accountsToCreate.size() + " accounts.");
                                    DatabaseManager.instance().getBankAccountService()
                                            .updateAllAsync(accountsToUpdate.values())
                                            .thenRun(() -> {
                                                United.logger()
                                                        .info("Updated " + accountsToUpdate.size() + " accounts.");
                                            });

                                });
                    });

        } catch (Exception ex) {
            United.logger().error(ex.getMessage());
            return;
        }
    }

}
