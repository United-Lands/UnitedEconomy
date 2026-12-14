package org.unitedlands.economy.commands.handlers;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.unitedlands.annotations.UnitedSubCommand;
import org.unitedlands.economy.classes.config.UnitedEconomyConfig;
import org.unitedlands.economy.commands.CmdMoney;
import org.unitedlands.economy.managers.BankAccountManager;
import org.unitedlands.registrars.command.UnitedCommandExecutor;
import org.unitedlands.utils.United;
import org.unitedlands.utils.UnitedEconomy;

@UnitedSubCommand(
    parent = CmdMoney.class, 
    name = "give", 
    usage = "/ulm give <account_holder> <amount> [currency] [silent]"
)
public class CmdMoneyGive implements UnitedCommandExecutor {

    @Override
    public List<String> handleTab(CommandSender sender, String[] args) {
        switch (args.length) {
            case 1:
                return Bukkit.getOnlinePlayers().stream().map(Player::getName).collect(Collectors.toList());
            case 3:
                return new ArrayList<String>(UnitedEconomyConfig.get().currencies().keys());
            default:
                break;
        }
        return null;
    }

    @Override
    public void handleCommand(CommandSender sender, String[] args) {

        if (args.length < 2 || args.length > 4) {
            sendUsage(sender);
            return;
        }

        var targetPlayer = Bukkit.getOfflinePlayer(args[0]);
        if (targetPlayer.getLastLogin() == 0) {
            United.messenger().send(sender, "errors.player-not-found", args[0]);
            return;
        }

        var amount = United.economy().parseAmount(args[1]);
        if (amount == null) {
            United.messenger().send(sender, "errors.invalid-amount", args[1],
                    UnitedEconomy.MAX_AMOUNT.toPlainString());
            return;
        }

        if (amount.signum() <= 0) {
            United.messenger().send(sender, "errors.amount-not-positive");
            return;
        }

        var silent = args.length > 2 && args[args.length - 1].equals("silent");
        var currencyKey = UnitedEconomyConfig.get().defaultCurrency();
        if (args.length > 2 && !args[2].equals("silent")) {
            if (!UnitedEconomyConfig.get().currencies().has(args[2])) {
                United.messenger().send(sender, "errors.unknown-currency", args[2]);
                return;
            }
            currencyKey = args[2];
        }
        var currency = UnitedEconomyConfig.get().currencies().get(currencyKey);

        var newBalance = BankAccountManager.instance().deposit(targetPlayer.getUniqueId(), targetPlayer.getName(),
                amount,
                null, currencyKey);

        United.messenger().send(sender, "give",
                args[0],
                String.format(currency.format(), amount),
                String.format(currency.format(), newBalance));

        // If general notifications are off and silent flag is not set, notify the player
        var onlineTarget = targetPlayer.getPlayer();
        if (!UnitedEconomyConfig.get().notifyPlayers() && !silent && onlineTarget != null) {
            United.messenger().send(onlineTarget, "account-deposit",
                    String.format(currency.format(), amount),
                    String.format(currency.format(), newBalance));
        }
  
    }

}
