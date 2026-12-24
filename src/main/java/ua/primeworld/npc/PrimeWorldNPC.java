package ua.primeworld.npc;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import net.minecraft.server.v1_16_R3.*;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.*;
import org.bukkit.craftbukkit.v1_16_R3.CraftServer;
import org.bukkit.craftbukkit.v1_16_R3.CraftWorld;
import org.bukkit.craftbukkit.v1_16_R3.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.reflect.Method;
import java.util.*;

public class PrimeWorldNPC extends JavaPlugin implements Listener, CommandExecutor {
    private final Map<String, EntityPlayer> live = new HashMap<String, EntityPlayer>();
    private final Map<UUID, Location> lastLocations = new HashMap<UUID, Location>();
    private final Map<UUID, Location> logoutLocations = new HashMap<UUID, Location>();
    private final Map<UUID, Set<Integer>> injected = new HashMap<UUID, Set<Integer>>();

    @Override public void onEnable() {
        saveDefaultConfig();
        getCommand("pwnpc").setExecutor(this);
        Bukkit.getPluginManager().registerEvents(this, this);
        for (String id : getConfig().getConfigurationSection("npcs") == null ? Collections.<String>emptySet() : getConfig().getConfigurationSection("npcs").getKeys(false)) {
            spawnNpc(id);
        }
        for (Player p : Bukkit.getOnlinePlayers()) { inject(p); }
        getLogger().info("PrimeWorldNPC enabled.");
    }

    @Override public void onDisable() {
        for (EntityPlayer npc : live.values()) removeNpcPackets(npc);
        live.clear();
        for (Player p : Bukkit.getOnlinePlayers()) uninject(p);
    }

    @EventHandler public void onJoin(PlayerJoinEvent e) {
        Bukkit.getScheduler().runTaskLater(this, new Runnable() { public void run() {
            inject(e.getPlayer());
            for (EntityPlayer npc : live.values()) sendSpawn(e.getPlayer(), npc);
        }}, 20L);
    }

    @EventHandler public void onHubCommands(PlayerCommandPreprocessEvent e) {
        if (e.getPlayer().getWorld().getName().equalsIgnoreCase(getConfig().getString("hub-world", "hub")) && !e.getPlayer().isOp() && !e.getPlayer().hasPermission("primeworldnpc.bypass") && !e.getPlayer().hasPermission("primeworldnpc.admin")) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(color(getConfig().getString("blocked-world-message", "&cУ хабі ця команда недоступна.")));
        }
    }

    @EventHandler public void onQuit(PlayerQuitEvent e) {
        logoutLocations.put(e.getPlayer().getUniqueId(), e.getPlayer().getLocation().clone());
        getConfig().set("last." + e.getPlayer().getUniqueId().toString(), serialize(e.getPlayer().getLocation()));
        saveConfig();
        uninject(e.getPlayer());
    }

    private String color(String s) { return ChatColor.translateAlternateColorCodes('&', s); }
    private Location deserialize(String s) {
        if (s == null) return null;
        String[] a=s.split(",");
        if(a.length<6) return null;
        World w=Bukkit.getWorld(a[0]); if(w==null)return null;
        try{return new Location(w,Double.parseDouble(a[1]),Double.parseDouble(a[2]),Double.parseDouble(a[3]),Float.parseFloat(a[4]),Float.parseFloat(a[5]));}catch(Exception ex){return null;}
    }
    private String serialize(Location l) { return l.getWorld().getName()+","+l.getX()+","+l.getY()+","+l.getZ()+","+l.getYaw()+","+l.getPitch(); }

    private void spawnNpc(String id) {
        String base="npcs."+id+".";
        Location loc=deserialize(getConfig().getString(base+"location"));
        if(loc==null)return;
        MinecraftServer server=((CraftServer)Bukkit.getServer()).getServer();
        WorldServer world=((CraftWorld)loc.getWorld()).getHandle();
        String name=getConfig().getString(base+"name",id);
        GameProfile profile=new GameProfile(UUID.nameUUIDFromBytes(("PrimeWorldNPC:"+id).getBytes()), name.length()>16?name.substring(0,16):name);
        String texture=getConfig().getString(base+"texture");
        String signature=getConfig().getString(base+"signature");
        if(texture!=null&&!texture.isEmpty()) {
            if(signature==null) profile.getProperties().put("textures",new Property("textures",texture));
            else profile.getProperties().put("textures",new Property("textures",texture,signature));
        }
        EntityPlayer npc=new EntityPlayer(server,world,profile,new PlayerInteractManager(world));
        npc.setLocation(loc.getX(),loc.getY(),loc.getZ(),loc.getYaw(),loc.getPitch());
        live.put(id,npc);
        for(Player p:Bukkit.getOnlinePlayers()) sendSpawn(p,npc);
    }

    private void sendSpawn(Player p, EntityPlayer npc) {
        PlayerConnection c=((CraftPlayer)p).getHandle().playerConnection;
        c.sendPacket(new PacketPlayOutPlayerInfo(PacketPlayOutPlayerInfo.EnumPlayerInfoAction.ADD_PLAYER,npc));
        c.sendPacket(new PacketPlayOutNamedEntitySpawn(npc));
        c.sendPacket(new PacketPlayOutEntityHeadRotation(npc,(byte)(npc.yaw*256.0F/360.0F)));
        Bukkit.getScheduler().runTaskLater(this,new Runnable(){public void run(){
            if(p.isOnline()) ((CraftPlayer)p).getHandle().playerConnection.sendPacket(new PacketPlayOutPlayerInfo(PacketPlayOutPlayerInfo.EnumPlayerInfoAction.REMOVE_PLAYER,npc));
        }},40L);
    }

    private void removeNpcPackets(EntityPlayer npc) {
        for(Player p:Bukkit.getOnlinePlayers()) {
            PlayerConnection c=((CraftPlayer)p).getHandle().playerConnection;
            c.sendPacket(new PacketPlayOutEntityDestroy(npc.getId()));
            c.sendPacket(new PacketPlayOutPlayerInfo(PacketPlayOutPlayerInfo.EnumPlayerInfoAction.REMOVE_PLAYER,npc));
        }
    }

    private void inject(final Player player) {
        try {
            ChannelPipeline pipe=((CraftPlayer)player).getHandle().playerConnection.networkManager.channel.pipeline();
            if(pipe.get("pwnpc_click")!=null)return;
            pipe.addBefore("packet_handler","pwnpc_click",new ChannelDuplexHandler(){
                @Override public void channelRead(ChannelHandlerContext ctx,Object packet)throws Exception{
                    if(packet instanceof PacketPlayInUseEntity) {
                        int entityId=readEntityId(packet);
                        if(entityId!=-1) Bukkit.getScheduler().runTask(PrimeWorldNPC.this,new Runnable(){public void run(){handleClick(player,entityId);}});
                    }
                    super.channelRead(ctx,packet);
                }
            });
        } catch(Exception ex){getLogger().warning("Could not install NPC click listener for "+player.getName()+": "+ex.getMessage());}
    }
    private int readEntityId(Object packet) {
        try { for(Method m:packet.getClass().getDeclaredMethods()) { if(m.getParameterTypes().length==0 && m.getReturnType()==int.class) {m.setAccessible(true); return ((Integer)m.invoke(packet)).intValue();} } } catch(Exception ignored){}
        return -1;
    }
    private void handleClick(Player p,int entityId) {
        for(String id:live.keySet()) {
            EntityPlayer npc=live.get(id);
            if(npc.getId()!=entityId)continue;
            String action=getConfig().getString("npcs."+id+".action","none");
            if("spawn".equalsIgnoreCase(action)) {
                World w=p.getWorld();
                p.teleport(w.getSpawnLocation());
                p.sendMessage(color("&aТи телепортований на спавн."));
            } else if("back".equalsIgnoreCase(action)) {
                Location l=logoutLocations.get(p.getUniqueId());
                if(l==null) l=deserialize(getConfig().getString("last."+p.getUniqueId().toString()));
                if(l!=null) {p.teleport(l);p.sendMessage(color("&aТи повернувся на останнє місце виходу."));}
                else p.sendMessage(color("&cЗбереженого місця виходу немає."));
            }
            return;
        }
    }
    private void uninject(Player p) {
        try { ChannelPipeline pipe=((CraftPlayer)p).getHandle().playerConnection.networkManager.channel.pipeline(); if(pipe.get("pwnpc_click")!=null)pipe.remove("pwnpc_click"); } catch(Exception ignored){}
    }

    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] a) {
        if(!(sender instanceof ConsoleCommandSender) && !sender.isOp() && !sender.hasPermission("primeworldnpc.admin")) {sender.sendMessage(color("&cНедостатньо прав."));return true;}
        Player p = sender instanceof Player ? (Player) sender : null;
        if(a.length==0){p.sendMessage(color("&dPrimeWorldNPC &7| /pwnpc create <id> <name>"));p.sendMessage(color("&7/pwnpc remove <id> | move <id> | rename <id> <name>"));p.sendMessage(color("&7/pwnpc action <id> <spawn|back|none>"));p.sendMessage(color("&7/pwnpc skin <id> <texture> <signature>"));p.sendMessage(color("&7/pwnpc list"));return true;}
        if("list".equalsIgnoreCase(a[0])) {org.bukkit.configuration.ConfigurationSection sec=getConfig().getConfigurationSection("npcs");sender.sendMessage(color("&dNPC: &f"+(sec==null?"немає":sec.getKeys(false))));return true;}
        if(a.length>=3 && "create".equalsIgnoreCase(a[0])) {
            if (p == null) { sender.sendMessage("Цю команду потрібно виконати в грі."); return true; }
            String id=a[1].toLowerCase(Locale.ROOT);
            if(getConfig().contains("npcs."+id)){p.sendMessage(color("&cТакий NPC вже існує."));return true;}
            getConfig().set("npcs."+id+".name",a[2]);getConfig().set("npcs."+id+".location",serialize(p.getLocation()));getConfig().set("npcs."+id+".action","none");saveConfig();spawnNpc(id);p.sendMessage(color("&aNPC створено."));return true;
        }
        if(a.length>=2 && "remove".equalsIgnoreCase(a[0])) {
            EntityPlayer npc=live.remove(a[1]);if(npc!=null)removeNpcPackets(npc);
            getConfig().set("npcs."+a[1],null);saveConfig();sender.sendMessage(color("&aNPC видалено."));return true;
        }
        if(a.length>=2 && "rename".equalsIgnoreCase(a[0])) {
            if (p == null) { sender.sendMessage("Цю команду потрібно виконати в грі."); return true; }
            if(!getConfig().contains("npcs."+a[1])) {p.sendMessage(color("&cNPC не знайдено."));return true;}
            if(a.length<3) {p.sendMessage(color("&cВикористання: /pwnpc rename <id> <name>"));return true;}
            getConfig().set("npcs."+a[1]+".name",a[2]);saveConfig();EntityPlayer old=live.remove(a[1]);if(old!=null)removeNpcPackets(old);spawnNpc(a[1]);p.sendMessage(color("&aІм\u0027я NPC змінено."));return true;
        }
        if(a.length>=2 && "move".equalsIgnoreCase(a[0])) {
            if (p == null) { sender.sendMessage("Цю команду потрібно виконати в грі."); return true; }
            EntityPlayer npc=live.remove(a[1]);if(npc!=null)removeNpcPackets(npc);
            getConfig().set("npcs."+a[1]+".location",serialize(p.getLocation()));saveConfig();spawnNpc(a[1]);p.sendMessage(color("&aNPC переміщено."));return true;
        }
        if(a.length>=3 && "action".equalsIgnoreCase(a[0])) {
            getConfig().set("npcs."+a[1]+".action",a[2]);saveConfig();p.sendMessage(color("&aДію NPC збережено."));return true;
        }
        if(a.length>=4 && "skin".equalsIgnoreCase(a[0])) {
            getConfig().set("npcs."+a[1]+".texture",a[2]);getConfig().set("npcs."+a[1]+".signature",a[3]);saveConfig();
            EntityPlayer old=live.remove(a[1]);if(old!=null)removeNpcPackets(old);spawnNpc(a[1]);p.sendMessage(color("&aСкін оновлено."));return true;
        }
        p.sendMessage(color("&cНевірна команда. /pwnpc"));return true;
    }
}