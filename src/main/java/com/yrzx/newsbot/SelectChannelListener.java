package com.yrzx.newsbot;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.DefaultMemberPermissions;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.OptionType;

public final class SelectChannelListener extends ListenerAdapter {
    private static final String COMMAND_NAME = "selectchannel";
    private final BotState state;
    private final DiscordPublisher publisher;

    public SelectChannelListener(BotState state, DiscordPublisher publisher) {
        this.state = state;
        this.publisher = publisher;
    }

    public static void register(JDA jda) {
        var command = Commands.slash(COMMAND_NAME, "Choose the channel for English news translations")
                .addOptions(new OptionData(OptionType.CHANNEL, "channel", "Channel for translated news", true)
                        .setChannelTypes(ChannelType.TEXT))
                .setDefaultPermissions(DefaultMemberPermissions.enabledFor(Permission.MANAGE_SERVER));

        if (jda.getGuilds().isEmpty()) {
            jda.upsertCommand(command).queue(
                    ignored -> System.out.println("Registered global /selectchannel command."),
                    error -> System.err.println("Could not register /selectchannel: " + error.getMessage()));
        } else {
            jda.getGuilds().forEach(guild -> guild.upsertCommand(command).queue(
                    ignored -> System.out.println("Registered /selectchannel in " + guild.getName()),
                    error -> System.err.println("Could not register /selectchannel in " + guild.getName()
                            + ": " + error.getMessage())));
        }
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        if (!COMMAND_NAME.equals(event.getName())) return;
        if (event.getGuild() == null || event.getMember() == null
                || !event.getMember().hasPermission(Permission.MANAGE_SERVER)) {
            event.reply("You need the **Manage Server** permission to change the announcement channel.")
                    .setEphemeral(true).queue();
            return;
        }

        String channelId = event.getOption("channel").getAsChannel().getId();
        TextChannel channel = event.getGuild().getTextChannelById(channelId);
        if (channel == null) {
            event.reply("Please choose a regular text channel in this server.").setEphemeral(true).queue();
            return;
        }
        if (!event.getGuild().getSelfMember().hasPermission(channel, Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND)) {
            event.reply("I need **View Channel** and **Send Messages** permission in " + channel.getAsMention() + ".")
                    .setEphemeral(true).queue();
            return;
        }

        try {
            state.setChannelId(channel.getId());
            publisher.setChannelId(channel.getId());
            event.reply("Announcement channel set to " + channel.getAsMention() + ".")
                    .setEphemeral(true).queue();
            System.out.println("Announcement channel selected: " + channel.getId());
        } catch (Exception e) {
            event.reply("I couldn't save that channel. Check that the bot can write its state file.")
                    .setEphemeral(true).queue();
            System.err.println("Could not save selected Discord channel: " + e.getMessage());
        }
    }
}
