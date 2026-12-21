package shop;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.item.*;
import net.minecraft.nbt.*;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.world.PersistentState;
import java.util.*;
import static net.minecraft.server.command.CommandManager.*;

public class Shop implements ModInitializer {
    record Mineral(String name, Item item, int sell) { long buy(){ return sell * 13L; } }
    private static final List<Mineral> GOODS = List.of(new Mineral("구리",Items.COPPER_INGOT,1),new Mineral("에메랄드",Items.EMERALD,10),new Mineral("철",Items.IRON_INGOT,50),new Mineral("금",Items.GOLD_INGOT,120),new Mineral("다이아몬드",Items.DIAMOND,500),new Mineral("네더라이트",Items.NETHERITE_INGOT,1200));
    record Listing(UUID seller, ItemStack stack, long price) {}
    static class Data extends PersistentState {
        final Map<UUID,Long> money = new HashMap<>();
        final Map<UUID,String> names = new HashMap<>();
        final TreeMap<Long,Listing> listings = new TreeMap<>();
        long next = 1;
        long balance(UUID id){return money.getOrDefault(id,0L);}
        static Data read(NbtCompound n){
            Data d = new Data(); d.next = Math.max(1,n.getLong("next"));
            for (NbtElement e:n.getList("accounts",10)) {
                NbtCompound a=(NbtCompound)e; UUID id=a.getUuid("id");
                d.money.put(id,a.getLong("money")); d.names.put(id,a.getString("name"));
            }
            for (NbtElement e:n.getList("listings",10)) {
                NbtCompound a=(NbtCompound)e;
                d.listings.put(a.getLong("id"),new Listing(a.getUuid("seller"),ItemStack.fromNbt(a.getCompound("stack")),a.getLong("price")));
            }
            return d;
        }
        @Override public NbtCompound writeNbt(NbtCompound n){
            n.putLong("next",next); NbtList accounts=new NbtList(), offers=new NbtList();
            money.forEach((id,v)->{NbtCompound a=new NbtCompound(); a.putUuid("id",id); a.putLong("money",v); a.putString("name",names.getOrDefault(id,id.toString())); accounts.add(a);});
            listings.forEach((id,v)->{NbtCompound a=new NbtCompound(); a.putLong("id",id); a.putUuid("seller",v.seller()); a.putLong("price",v.price()); a.put("stack",v.stack().writeNbt(new NbtCompound())); offers.add(a);});
            n.put("accounts",accounts); n.put("listings",offers); return n;
        }
    }
    private static Data data(ServerCommandSource s){return s.getServer().getOverworld().getPersistentStateManager().getOrCreate(Data::read,Data::new,"mineral_shop");}
    private static String won(long v){return java.math.BigDecimal.valueOf(v,1).stripTrailingZeros().toPlainString()+"원";}
    private static int say(ServerCommandSource s,String msg){s.sendFeedback(()->Text.literal(msg),false);return 1;}
    private static int fail(ServerCommandSource s,String msg){s.sendError(Text.literal(msg));return 0;}
    public void onInitialize(){
        CommandRegistrationCallback.EVENT.register((d,r,e)->{
            var npc=literal("상점").executes(c->open(c.getSource(),0,0));
            for(boolean buy:new boolean[]{false,true}) npc.then(literal(buy?"구매":"판매").then(argument("광물",StringArgumentType.string()).suggests((c,b)->{for(var m:GOODS) if(m.name().startsWith(b.getRemaining())) b.suggest(StringArgumentType.escapeIfRequired(m.name()));return b.buildFuture();}).then(argument("수량",IntegerArgumentType.integer(1,buy?64:2304)).executes(c->npcTrade(c,buy)))));
            npc.then(literal("모두판매").executes(c->sellAll(c.getSource(),-1)));
            d.register(npc);
            d.register(literal("잔액").executes(c->{var s=c.getSource();return say(s,"잔액: "+won(data(s).balance(s.getPlayerOrThrow().getUuid())));}));
            d.register(literal("순위").executes(c->{var s=c.getSource();var a=data(s);say(s,"잔액 순위 TOP 10");int i=0;for(var row:a.money.entrySet().stream().sorted(Map.Entry.<UUID,Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey())).limit(10).toList()) say(s,(++i)+". "+a.names.get(row.getKey())+" — "+won(row.getValue()));return 1;}));
            var market=literal("유저상점").executes(c->open(c.getSource(),1,0));
            market.then(literal("목록").executes(c->list(c,0,false)).then(argument("페이지",IntegerArgumentType.integer(1)).executes(c->list(c,IntegerArgumentType.getInteger(c,"페이지")-1,false))));
            market.then(literal("내목록").executes(c->list(c,0,true)));
            market.then(literal("등록").then(argument("가격",LongArgumentType.longArg(1,Long.MAX_VALUE/10)).executes(Shop::offer)));
            for(boolean buy:new boolean[]{false,true}) market.then(literal(buy?"구매":"해제").then(argument("번호",LongArgumentType.longArg(1)).executes(c->take(c,buy))));
            d.register(market);
        });
    }
    // Give into the 36 main inventory slots only. Preflight before changing money or ownership.
    private static boolean give(ServerPlayerEntity p,ItemStack stack){
        var inv=p.getInventory(); int space=0;
        for(int i=0;i<36;i++) {var cur=inv.getStack(i); if(cur.isEmpty()) space+=Math.min(inv.getMaxCountPerStack(),stack.getMaxCount()); else if(ItemStack.canCombine(cur,stack)) space+=Math.max(0,Math.min(inv.getMaxCountPerStack(),cur.getMaxCount())-cur.getCount());}
        if(space<stack.getCount()) return false;
        int left=stack.getCount();
        for(int pass=0;pass<2 && left>0;pass++) for(int i=0;i<36 && left>0;i++){
            var cur=inv.getStack(i);
            if(pass==0 && !cur.isEmpty() && ItemStack.canCombine(cur,stack)) {int count=Math.min(left,Math.max(0,Math.min(inv.getMaxCountPerStack(),cur.getMaxCount())-cur.getCount()));cur.increment(count);left-=count;}
            else if(pass==1 && cur.isEmpty()){int count=Math.min(left,Math.min(inv.getMaxCountPerStack(),stack.getMaxCount()));var copy=stack.copy();copy.setCount(count);inv.setStack(i,copy);left-=count;}
        }
        inv.markDirty();return true;
    }
    private static void credit(Data d,ServerPlayerEntity p,long balance){d.money.put(p.getUuid(),balance);d.names.put(p.getUuid(),p.getGameProfile().getName());d.markDirty();}
    private static int npcTrade(CommandContext<ServerCommandSource> c,boolean buy) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        var s=c.getSource();var p=s.getPlayerOrThrow();var a=data(s);var id=p.getUuid();
        var m=GOODS.stream().filter(g->g.name().equals(StringArgumentType.getString(c,"광물"))).findFirst().orElse(null);
        if(m==null)return fail(s,"상점에서 거래할 수 없는 광물이야.");
        int qty=IntegerArgumentType.getInteger(c,"수량");long cost=qty*(buy?m.buy():m.sell()*10L);long bal=a.balance(id);
        if(buy){if(bal<cost)return fail(s,"잔액이 부족해.");if(!give(p,new ItemStack(m.item(),qty)))return fail(s,"인벤토리 공간이 부족해.");}
        else {
            var inv=p.getInventory();int total=0;
            for(int i=0;i<36;i++){var st=inv.getStack(i);if(st.isOf(m.item())&&!st.hasNbt())total+=st.getCount();}
            if(total<qty)return fail(s,"판매 가능한 일반 광물이 부족해.");
            if(bal>Long.MAX_VALUE-cost)return fail(s,"잔액 한도 초과.");
            int left=qty;
            for(int i=0;i<36&&left>0;i++){var st=inv.getStack(i);if(st.isOf(m.item())&&!st.hasNbt()){int amount=Math.min(left,st.getCount());st.decrement(amount);left-=amount;if(st.isEmpty())inv.setStack(i,ItemStack.EMPTY);}}
            inv.markDirty();
        }
        credit(a,p,buy?bal-cost:bal+cost);return say(s,m.name()+" "+qty+"개 "+(buy?"구매":"판매")+": "+won(cost));
    }
    private static int sellAll(ServerCommandSource s,int selected) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        var p=s.getPlayerOrThrow();var inv=p.getInventory();var a=data(s);
        long total=0,count=0;boolean[] remove=new boolean[36];
        for(int slot=0;slot<36;slot++){
            var st=inv.getStack(slot);if(st.isEmpty()||st.hasNbt())continue;
            for(int j=0;j<GOODS.size();j++)if((selected<0||selected==j)&&st.isOf(GOODS.get(j).item())){
                remove[slot]=true;count+=st.getCount();total+=st.getCount()*10L*GOODS.get(j).sell();break;
            }
        }
        if(count==0)return fail(s,"판매할 광물이 없어.");
        long bal=a.balance(p.getUuid());if(bal>Long.MAX_VALUE-total)return fail(s,"잔액 한도 초과.");
        for(int slot=0;slot<36;slot++)if(remove[slot])inv.setStack(slot,ItemStack.EMPTY);
        inv.markDirty();credit(a,p,bal+total);return say(s,"광물 "+count+"개 판매: "+won(total));
    }
    private static int offer(CommandContext<ServerCommandSource> c) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        var s=c.getSource();var p=s.getPlayerOrThrow();var a=data(s);var stack=p.getMainHandStack();
        if(stack.isEmpty()||stack.getCount()>Math.min(64,stack.getMaxCount()))return fail(s,"주 손에 등록할 물품을 최대 한 스택 들어 줘.");
        if(a.listings.values().stream().anyMatch(v->v.seller().equals(p.getUuid())&&v.stack().getItem()==stack.getItem()))return fail(s,"같은 아이템 종류는 한 번에 한 건만 등록할 수 있어.");
        if(a.next==Long.MAX_VALUE)return fail(s,"등록 번호 한도 초과.");
        long id=a.next++;a.listings.put(id,new Listing(p.getUuid(),stack.copy(),LongArgumentType.getLong(c,"가격")*10));
        p.setStackInHand(net.minecraft.util.Hand.MAIN_HAND,ItemStack.EMPTY);p.getInventory().markDirty();credit(a,p,a.balance(p.getUuid()));
        return say(s,"등록 완료: #"+id);
    }
    private static int take(CommandContext<ServerCommandSource> c,boolean buy) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        var s=c.getSource();var p=s.getPlayerOrThrow();var a=data(s);long num=LongArgumentType.getLong(c,"번호");var v=a.listings.get(num);var id=p.getUuid();
        if(v==null)return fail(s,"없는 등록 번호야.");
        if(buy==v.seller().equals(id))return fail(s,buy?"자기 물건은 구매할 수 없어.":"자기 물건만 해제할 수 있어.");
        if(buy&&(a.balance(id)<v.price()||a.balance(v.seller())>Long.MAX_VALUE-v.price()))return fail(s,"잔액이 부족하거나 판매자 잔액 한도를 초과해.");
        if(!give(p,v.stack()))return fail(s,"인벤토리 공간이 부족해. 등록은 그대로 유지돼.");
        if(buy){credit(a,p,a.balance(id)-v.price());a.money.put(v.seller(),a.balance(v.seller())+v.price());}
        a.listings.remove(num);a.markDirty();return say(s,buy?"구매 완료: "+won(v.price()):"등록 해제 및 물품 반환 완료.");
    }
    // Vanilla 6-row chest screen: decorative previews never enter player inventory.
    private static ItemStack icon(ItemStack base,String label,String... lore){
        var copy=base.copy(); if(label!=null)copy.setCustomName(Text.literal(label));
        var display=copy.getOrCreateSubNbt("display"); var lines=new NbtList();
        for(String line:lore)lines.add(NbtString.of(Text.Serializer.toJson(Text.literal(line))));
        display.put("Lore",lines); return copy;
    }
    private static int open(ServerCommandSource s,int mode,int page) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        var p=s.getPlayerOrThrow();var a=data(s);var inv=new net.minecraft.inventory.SimpleInventory(54);
        Map<Integer,Long> ids=new HashMap<>();
        if(mode==0){
            for(int j=0;j<GOODS.size();j++){
                var m=GOODS.get(j);
                inv.setStack(10+j,icon(new ItemStack(m.item()),m.name()+" 구매", "개당 "+won(m.buy()),"클릭: 1개 / Shift 클릭: 64개"));
                inv.setStack(28+j,icon(new ItemStack(m.item()),m.name()+" 판매", "개당 "+m.sell()+"원","왼쪽: 1개 / Shift+왼쪽: 64개","오른쪽: 수량 선택"));
            }
            inv.setStack(45,icon(new ItemStack(Items.HOPPER),"광물 모두 판매","클릭하면 일반 광물 6종 즉시 판매"));
            inv.setStack(53,icon(new ItemStack(Items.CHEST),"유저 상점"));
        }else if(mode==4){
            var m=GOODS.get(page);int[] amounts={1,8,16,32,64,128,256};
            for(int j=0;j<amounts.length;j++)inv.setStack(10+j,icon(new ItemStack(m.item()),amounts[j]+"개 판매",won(amounts[j]*10L*m.sell())));
            inv.setStack(22,icon(new ItemStack(Items.HOPPER),m.name()+" 전부 판매"));
            inv.setStack(31,icon(new ItemStack(Items.BOOK),"직접 수량: /상점 판매 \""+m.name()+"\" <수량>"));
            inv.setStack(53,icon(new ItemStack(Items.ARROW),"광물 상점으로"));
        }else if(mode==3){
            long[] prices={1,10,50,100,500,1000,5000,10000,50000};
            for(int j=0;j<prices.length;j++)inv.setStack(9+j,icon(new ItemStack(Items.GOLD_NUGGET),"총 "+prices[j]+"원에 등록"));
            inv.setStack(22,icon(new ItemStack(Items.BOOK),"주 손의 스택을 등록", "원하는 가격 직접 입력: /유저상점 등록 <가격>"));
            inv.setStack(53,icon(new ItemStack(Items.ARROW),"유저 상점으로"));
        }else{
            var rows=a.listings.entrySet().stream().filter(x->mode!=2||x.getValue().seller().equals(p.getUuid())).skip(page*45L).limit(46).toList();
            for(int j=0;j<Math.min(45,rows.size());j++){
                var r=rows.get(j);var v=r.getValue();ids.put(j,r.getKey());
                inv.setStack(j,icon(v.stack(),null,"#"+r.getKey()+" | "+won(v.price()),"판매자: "+a.names.get(v.seller()),mode==2?"클릭: 등록 해제":"클릭: 구매"));
            }
            if(page>0)inv.setStack(45,icon(new ItemStack(Items.ARROW),"이전 페이지"));
            if(rows.size()>45)inv.setStack(46,icon(new ItemStack(Items.ARROW),"다음 페이지"));
            inv.setStack(47,icon(new ItemStack(Items.WRITABLE_BOOK),"내 등록 물품"));
            inv.setStack(48,icon(new ItemStack(Items.CHEST),"전체 매물"));
            inv.setStack(50,icon(new ItemStack(Items.EMERALD),"주 손 물품 등록"));
            inv.setStack(53,icon(new ItemStack(Items.ARROW),"기본 상점"));
        }
        inv.setStack(49,icon(new ItemStack(Items.GOLD_INGOT),"잔액: "+won(a.balance(p.getUuid()))));
        p.openHandledScreen(new net.minecraft.screen.SimpleNamedScreenHandlerFactory((sync,playerInv,who)->
            new net.minecraft.screen.GenericContainerScreenHandler(net.minecraft.screen.ScreenHandlerType.GENERIC_9X6,sync,playerInv,inv,6){
                @Override public ItemStack quickMove(net.minecraft.entity.player.PlayerEntity who,int slot){return ItemStack.EMPTY;}
                @Override public void onSlotClick(int slot,int button,net.minecraft.screen.slot.SlotActionType action,net.minecraft.entity.player.PlayerEntity who){
                    if(who!=p||slot<0||slot>=54||(button!=0&&!(button==1&&mode==0&&slot>=28&&slot<=33&&action==net.minecraft.screen.slot.SlotActionType.PICKUP))||inv.getStack(slot).isEmpty())return;
                    boolean shift=action==net.minecraft.screen.slot.SlotActionType.QUICK_MOVE;
                    if(action!=net.minecraft.screen.slot.SlotActionType.PICKUP&&!(shift&&mode==0))return;
                    try{
                        String cmd=null;int nextMode=mode,nextPage=page;
                        if(mode==0){
                            if(slot==45){if(shift)return;sellAll(s,-1);}
                            else if(button==1){nextMode=4;nextPage=slot-28;}
                            else if(slot==53){nextMode=1;nextPage=0;}
                            else {boolean buy=slot>=10&&slot<16;int idx=buy?slot-10:slot-28;if(idx<0||idx>=6)return;
                                cmd="상점 "+(buy?"구매":"판매")+" \""+GOODS.get(idx).name()+"\" "+(shift?64:1);}
                        }else if(mode==4){
                            int[] amounts={1,8,16,32,64,128,256};
                            if(slot==53){nextMode=0;nextPage=0;}
                            else if(slot==22)sellAll(s,page);
                            else if(slot>=10&&slot<=16)cmd="상점 판매 \""+GOODS.get(page).name()+"\" "+amounts[slot-10];
                            else return;
                        }else if(mode==3){
                            if(slot==53){nextMode=1;nextPage=0;}
                            else if(slot>=9&&slot<18){long[] prices={1,10,50,100,500,1000,5000,10000,50000};cmd="유저상점 등록 "+prices[slot-9];nextMode=2;nextPage=0;}else return;
                        }else if(ids.containsKey(slot)){cmd="유저상점 "+(mode==2?"해제":"구매")+" "+ids.get(slot);nextPage=0;}
                        else switch(slot){case 45->nextPage--;case 46->nextPage++;case 47->{nextMode=2;nextPage=0;}case 48->{nextMode=1;nextPage=0;}case 50->{nextMode=3;nextPage=0;}case 53->{nextMode=0;nextPage=0;}default->{return;}}
                        if(cmd!=null)s.getServer().getCommandManager().executeWithPrefix(s,cmd);
                        open(s,nextMode,nextPage);
                    }catch(com.mojang.brigadier.exceptions.CommandSyntaxException ex){fail(s,ex.getMessage());}
                }
            },Text.literal(mode==0?"광물 상점":mode==4?GOODS.get(page).name()+" 판매 수량":mode==1?"유저 상점 · "+(page+1):mode==2?"내 등록 물품 · "+(page+1):"등록 가격 선택")));
        return 1;
    }
    private static int list(CommandContext<ServerCommandSource> c,int page,boolean mine) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        var s=c.getSource();var id=s.getPlayerOrThrow().getUuid();var a=data(s);
        var rows=a.listings.entrySet().stream().filter(x->!mine||x.getValue().seller().equals(id)).skip(page*10L).limit(mine?Long.MAX_VALUE:10).toList();
        if(rows.isEmpty())return say(s,"표시할 등록 물품이 없어.");
        for(var row:rows){var v=row.getValue();var st=v.stack();var line=Text.literal("#"+row.getKey()+" | ").append(st.toHoverableText()).append(" ×"+st.getCount()+" | "+won(v.price())+" | "+a.names.get(v.seller()));s.sendFeedback(()->line,false);}
        return 1;
    }
}
