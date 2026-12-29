package nomadic_survival;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketConditionAPI;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.impl.campaign.RepairGantry;
import com.fs.starfarer.api.impl.campaign.ids.*;
import com.fs.starfarer.api.impl.campaign.intel.GenericMissionManager;
import com.fs.starfarer.api.impl.campaign.procgen.ConditionGenDataSpec;
import com.fs.starfarer.api.impl.campaign.rulecmd.AddRemoveCommodity;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.WeightedRandomPicker;
import com.fs.starfarer.campaign.CampaignPlanet;
import nomadic_survival.campaign.intel.OperationIntel;
import nomadic_survival.integration.Nexerelin;
import org.lazywizard.console.Console;
import org.lwjgl.util.vector.Vector2f;

import java.awt.*;
import java.util.*;
import java.util.List;

import static com.fs.starfarer.api.Global.getSector;
import static nomadic_survival.ModPlugin.ENABLE_PLANET_OPS;
import static nomadic_survival.ModPlugin.MARK_NEW_OP_INTEL_AS_NEW;

public class Util {
    static PlanetAPI spaceportRemovalNeededForPlanet = null;
    static Float actualCrLossMultForRefitSetting = null;

    public static void setToFreeRefitState() {
        setToFreeRefitState(getInteractionPlanet());
    }
    public static void setToFreeRefitState(PlanetAPI planet) {
        revertToNormalState();

        MarketAPI marketOrNull = planet == null ? null : planet.getMarket();

        if(marketOrNull != null && marketOrNull.isPlanetConditionMarketOnly()) {
            actualCrLossMultForRefitSetting = Global.getSettings().getFloat("crLossMultForRefit");
            Global.getSettings().setFloat("crLossMultForRefit", 0f);

            boolean alreadyHasSpaceport = false;

            for (Industry ind : marketOrNull.getIndustries()) {
                if (ind.getSpec().hasTag(Industries.TAG_SPACEPORT)) {
                    alreadyHasSpaceport = true;
                    break;
                }
            }

            if (!alreadyHasSpaceport) {
                spaceportRemovalNeededForPlanet = planet;
                marketOrNull.addIndustry(Industries.SPACEPORT);
            }
        }
    }
    public static void revertToNormalState() {
        if(actualCrLossMultForRefitSetting != null) {
            Global.getSettings().setFloat("crLossMultForRefit", actualCrLossMultForRefitSetting);
            actualCrLossMultForRefitSetting = null;
        }

        if(spaceportRemovalNeededForPlanet != null) {
            spaceportRemovalNeededForPlanet.getMarket().removeIndustry(Industries.SPACEPORT, null, false);
            spaceportRemovalNeededForPlanet = null;
        }
    }
    public static List<OperationIntel> addOpsToPlanet(PlanetAPI planet, String opTypeId) {
        List<OperationIntel> retVal = OperationIntel.getAllForPlanet(planet);
        boolean planetIsClaimed = Util.isPlanetClaimedByNPC(planet);
        boolean planetIsColonized = Util.isPlanetColonizedByNPC(planet);
        Random rand = new Random(planet.getMemoryWithoutUpdate().getLong(MemFlags.SALVAGE_SEED));
        WeightedRandomPicker<OperationType> picker = new WeightedRandomPicker<>(rand);
        Stack<OperationType> guaranteedPicks = new Stack<>();
        List<MarketConditionAPI> copyOfMCs = new ArrayList<>(planet.getMarket().getConditions());
        List<OperationType> listToModifyAndReturn = new LinkedList<>();

        // For the sake of operation types that don't require conditions
        copyOfMCs.add(null);

        // No more operations will be accepted once this is picked
        picker.add(null, planet.getMarket().getHazardValue() * (planetIsClaimed ? 2 : 1));

        for (MarketConditionAPI mc : copyOfMCs) {
            for (OperationType type : OperationType.getAllForCondition(mc, listToModifyAndReturn)) {
                if((opTypeId == null || type.getId().equals(opTypeId))
                        && type.isPossibleOnPlanet(planet)
                        && (!planetIsClaimed || !type.isAbundanceRequired())
                        && (!planetIsClaimed || type.getOccurrenceLimit() == Integer.MAX_VALUE)
                        && (type.getOccurrenceCount() < type.getOccurrenceLimit())) {

                    float weight = type.getOccurrenceWeight(mc);

                    if(type.getBaseOccurrenceWeight() < 0 || type.getBaseOccurrenceWeight() >= 999) {
                        guaranteedPicks.add(type);
                    } else if(weight > 0 && !planetIsColonized) picker.add(type, weight);
                }
            }
        }

        for (int i = retVal.size(); i < ModPlugin.MAX_OPERATION_TYPES_PER_PLANET && !picker.isEmpty();) {
            OperationType type = guaranteedPicks.isEmpty() ? picker.pickAndRemove() : guaranteedPicks.pop();

            if (type != null) {
                boolean skipDuplicateName = false;

                for (OperationIntel other : retVal) {
                    if (other.getType().getName().equals(type.getName())) {
                        skipDuplicateName = true;
                        break;
                    }
                }

                if(!skipDuplicateName) {
                    // The new op is added to the return value when it registers itself during creation
                    OperationIntel newOp = new OperationIntel(type, planet, rand);

                    if(planetIsClaimed) newOp.despoil();

                    ++i;
                }
            } else break;
        }

        return retVal;
    }
    public static boolean isValidOpPlanet(PlanetAPI planet) {
        return planet != null
                && planet.getMarket() != null
                && !planet.hasTag(Tags.NOT_RANDOM_MISSION_TARGET)
                && !Misc.isInAbyss(planet.getLocationInHyperspace());
    }
    public static void maybeAddOpToPlanet(PlanetAPI planet, String opID) {
        List<OperationIntel> retVal;

        if(!isValidOpPlanet(planet)) {
            retVal = null;
        } else {
            retVal = addOpsToPlanet(planet, opID);
        }

        if(retVal != null && planet.getMarket() != null && planet.getMarket().getSurveyLevel() == MarketAPI.SurveyLevel.FULL) {
            for (OperationIntel intel : retVal) {
                intel.addToIntelManager(false);
            }
        }
    }
    public static List<OperationIntel> getOperationsAvailableAtPlanet(PlanetAPI planet, boolean addIntel) {
        List<OperationIntel> retVal;

        if(!ENABLE_PLANET_OPS || !isValidOpPlanet(planet)) {
            retVal = null;
        } else if(OperationIntel.existsForPlanet(planet)) {
            retVal = OperationIntel.getAllForPlanet(planet);
        } else {
            retVal = addOpsToPlanet(planet, null);
        }

        if(addIntel && retVal != null) {
            for (OperationIntel intel : retVal) {
                intel.addToIntelManager(MARK_NEW_OP_INTEL_AS_NEW);
            }
        }

        return retVal;
    }
    public static void teleportEntity(SectorEntityToken entityToMove, SectorEntityToken destination) {
        entityToMove.getContainingLocation().removeEntity(entityToMove);
        destination.getContainingLocation().addEntity(entityToMove);
        Global.getSector().setCurrentLocation(destination.getContainingLocation());
        entityToMove.setLocation(destination.getLocation().x,
                destination.getLocation().y-150);
    }
    public static String alphabetizeNumber(float num) {
        num *= 100;

        if(num < 10) return "000000" + num;
        else if(num < 100) return "00000" + num;
        else if(num < 1000) return "0000" + num;
        else if(num < 10000) return "000" + num;
        else if(num < 100000) return "00" + num;
        else if(num < 1000000) return "0" + num;
        else return "" + num;
    }
    public static String getShipOrFleet() {
        return Global.getSector().getPlayerFleet().getFleetData().getMembersListCopy().size() == 1 ? "ship" : "fleet";
    }
    public static String getLengthLimitedString(String str, int maxLength) {
        return str.length() <= maxLength ? str : str.substring(0, 17) + "...";
    }
    public static String getCargoTypeName(CommoditySpecAPI commodity) {
        if(commodity.isFuel()) return "fuel tanks";
        else if(commodity.isPersonnel()) return "crew quarters";
        else return "cargo holds";
    }
    public static boolean isPlanetClaimedByNPC(PlanetAPI planet) {
        FactionAPI claimingFaction = Misc.getClaimingFaction(planet);

        return claimingFaction != null && !claimingFaction.isPlayerFaction();
    }
    public static boolean isPlanetColonizedByNPC(PlanetAPI planet) {
        MarketAPI market = planet.getMarket();
        FactionAPI faction = market == null ? null : market.getFaction();

        return faction != null && !market.isPlanetConditionMarketOnly();
    }
    public static PlanetAPI getInteractionPlanet() {
        return getInteractionPlanet(Global.getSector().getCampaignUI().getCurrentInteractionDialog());
    }
    public static PlanetAPI getInteractionPlanet(InteractionDialogAPI dialog) {
        if(dialog == null) return null;

        SectorEntityToken target = dialog.getInteractionTarget();

        if(target instanceof CampaignPlanet) {
            return  (CampaignPlanet) target;
        } else if(target.getMarket() != null && target.getMarket().getPlanetEntity() != null) {
            return target.getMarket().getPlanetEntity();
        } else if(target.getOrbitFocus() instanceof PlanetAPI) {
            return  (PlanetAPI) target.getOrbitFocus();
        } else {
            return null;
        }
    }
    public static Color getAnomalyDataColor() {
        return Misc.getEnergyMountColor();
    }
    public static String getConditionIdOrGroupId(ConditionGenDataSpec spec) {
        String id = OperationType.NO_CONDITION_REQUIRED;

        if(spec != null) {
            boolean isValidGroup = spec.getGroup() != null
                    && ConditionAdjustments.INSTANCE_REGISTRY.containsKey(spec.getId());

            id = isValidGroup ? spec.getGroup() : spec.getId();
        }

        return id;
    }
    public static boolean isIdMatchedByConditionOrGroup(String id, MarketConditionAPI mc) {
        if(mc == null) return false;

        if(mc.getId().equals(id)) return true;

        return mc.getGenSpec() != null
                && mc.getGenSpec().getGroup() != null
                && mc.getGenSpec().getGroup().equals(id);
    }
    public static void refreshKnownOperations() {
        if(!ENABLE_PLANET_OPS) return;

        for (LocationAPI loc : Global.getSector().getAllLocations()) {
            for (SectorEntityToken token : loc.getAllEntities()) {
                final MarketAPI market = token.getMarket();
                final PlanetAPI planet = market == null ? null : market.getPlanetEntity();

                if (market != null && planet != null && market.getSurveyLevel() == MarketAPI.SurveyLevel.FULL) {
                    List<OperationIntel> ops = Util.getOperationsAvailableAtPlanet(planet, true);

                    if(ops != null) {
                        for(OperationIntel intel : ops) {
                            intel.setNew(false);
                        }
                    }
                }
            }
        }
    }
    public static Vector2f getFinalDestinationLocation() {
        Vector2f retVal = Global.getSector().getPlayerFleet().getLocationInHyperspace();
        CampaignUIAPI ui = Global.getSector().getCampaignUI();
        SectorEntityToken target = ui.getCurrentCourseTarget();
        SectorEntityToken next;


        while(target != null) {
            retVal = target.getLocationInHyperspace();
            next = ui.getNextStepForCourse(target);

            if(target == next) break;
            else target = next;
        }

        return retVal;
    }
    public static boolean isPossibleForAnyMapToBeSeen() {
        CoreUITabId tab = Global.getSector().getCampaignUI().getCurrentCoreTab();
        boolean isInDialog = Global.getSector().getCampaignUI().getCurrentInteractionDialog() != null;

        return tab == CoreUITabId.INTEL || tab == CoreUITabId.MAP || isInDialog;
    }
    public static void removeIntelOfSpecificClass(Class type) {
        GenericMissionManager gm = GenericMissionManager.getInstance();
        IntelManagerAPI im = Global.getSector().getIntelManager();
        List<IntelInfoPlugin> toDequeue = new ArrayList();

        for(IntelInfoPlugin intel : im.getIntel(type)) {
            // getIntel will return NS_ classes as well, so the conditional is necessary
            if(intel.getClass().isAssignableFrom(type)) {
                im.removeIntel(intel);
            }
        }

        for(IntelInfoPlugin intel : im.getCommQueue(type)) {
            if(intel.getClass().isAssignableFrom(type)) {
                toDequeue.add(intel);
            }
        }

        for(IntelInfoPlugin o : toDequeue) im.unqueueIntel(o);

        Iterator<EveryFrameScript> scriptIter = gm.getActive().iterator();
        while (scriptIter.hasNext()) {
            EveryFrameScript script = scriptIter.next();

            if(script.getClass().isAssignableFrom(type)){
                scriptIter.remove();
            }
        }
    }
    public static int getMissionPayForTravelTo(SectorEntityToken entity) {
        int vanillaDistanceBonus = (int) Misc.getDistance(new Vector2f(), entity.getLocationInHyperspace());
        int modDistanceBonus = Math.max(0, vanillaDistanceBonus - 20000);
        modDistanceBonus /= Global.getSettings().getUnitsPerLightYear();
        modDistanceBonus *= ModPlugin.ADDITIONAL_MISSION_PAY_PER_LY_FROM_CORE_WORLDS;

        return  20000 + ((vanillaDistanceBonus + modDistanceBonus) / 10000) * 10000;
    }
    public static boolean isCargoSameExcludingCrew(CargoAPI a, CargoAPI b) {
        CargoAPI one = Global.getFactory().createCargo(true);
        one.addAll(a);
        one.removeCrew(one.getCrew());
        one.sort();

        CargoAPI two = Global.getFactory().createCargo(true);
        two.addAll(b);
        two.removeCrew(two.getCrew());
        two.sort();


        if (one.getStacksCopy().size() != two.getStacksCopy().size()) return false;

        List<CargoStackAPI> stacks1 = one.getStacksCopy();
        List<CargoStackAPI> stacks2 = two.getStacksCopy();
        for (int i = 0; i < stacks1.size(); i++) {
            CargoStackAPI s1 = stacks1.get(i);
            CargoStackAPI s2 = stacks2.get(i);

            if ((s1 == null || s2 == null) && s1 != s2) return false;
            if (s1.getSize() != s2.getSize()) return false;
            if (s1.getType() != s2.getType()) return false;
            if ((s1.getData() == null || s2.getData() == null) && s1.getData() != s2.getData()) return false;
            if (!s1.getData().equals(s2.getData())) return false;
        }


        return true;
    }
    public static WeightedRandomPicker<PlanetAPI> getPlanetPicker() {
        final long DETERMINISTIC_SEED = 123456;
        WeightedRandomPicker<PlanetAPI> picker = new WeightedRandomPicker(new Random(DETERMINISTIC_SEED));

        for (LocationAPI loc : getSector().getAllLocations()) {
            for (PlanetAPI planet : loc.getPlanets()) {
                if (!planet.isStar()) {
                    picker.add(planet);
                }
            }
        }

        return picker;
    }
    public static boolean isWithinInteractionRange(SectorEntityToken token) {
        if(token.isInCurrentLocation()) {
            CampaignFleetAPI pf = Global.getSector().getPlayerFleet();
            float dist = Misc.getDistance(token, pf);
            float radii = token.getRadius() + pf.getRadius();
            float diff = dist - radii;

            return diff < 1;
        }

        return false;
    }
    public static void adjustCommodityWithMessage(String commodityID, int amount, CargoAPI cargo, TextPanelAPI text) {
        if(amount > 0) {
            cargo.addCommodity(commodityID, amount);
            AddRemoveCommodity.addCommodityGainText(commodityID, amount, text);
        } else if(amount < 0) {
            cargo.removeCommodity(commodityID, -amount);
            AddRemoveCommodity.addCommodityLossText(commodityID, amount, text);
        }
    }
    public static float getSteadySensorStrength(CampaignFleetAPI fleet) {
        final String CHEAT_ID = "lw_console_reveal";
        final String SENSOR_BURST_ID = Abilities.SENSOR_BURST + "_ability_mod";
        final StatBonus rangeMod = fleet.getStats().getSensorRangeMod();
        final StatBonus strengthMod = fleet.getStats().getSensorStrengthMod();
        float retVal = fleet.getSensorStrength();

        if (strengthMod.getFlatBonus(CHEAT_ID) != null) {
            retVal -= strengthMod.getFlatBonus(CHEAT_ID).getValue();
        }

        retVal = fleet.getSensorRangeMod().computeEffective(retVal);

        if (rangeMod.getFlatBonus(CHEAT_ID) != null) {
            retVal -= rangeMod.getFlatBonus(CHEAT_ID).getValue();
        }

        if (rangeMod.getFlatBonus(SENSOR_BURST_ID) != null) {
            retVal -= rangeMod.getFlatBonus(SENSOR_BURST_ID).getValue();
        }

        return retVal;
    }
    public static float getAssaultPower(CampaignFleetAPI fleet) {
        float marines = fleet.getCargo().getMarines();
        float support = Misc.getFleetwideTotalMod(fleet, Stats.FLEET_GROUND_SUPPORT, 0f);
        if (support > marines) support = marines;

        StatBonus attackerBase = new StatBonus();

        //defenderBase.modifyFlatAlways("base", baseDef, "Base value for a size " + market.getSize() + " colony");

        attackerBase.modifyFlatAlways("core_marines", marines, "Marines on board");
        attackerBase.modifyFlatAlways("core_support", support, "Fleet capability for ground support");

        // "Tactical Drills" skill states "+50% effectiveness of ground operations" so the effect is applied
        StatBonus attacker = fleet.getStats().getDynamic().getMod(Stats.PLANETARY_OPERATIONS_MOD);

        return attacker.computeEffective(attackerBase.computeEffective(0f));
    }
    public static float getSalvageBonus(CampaignFleetAPI fleet) {
        float retVal = RepairGantry.getAdjustedGantryModifier(fleet, null, 0);
        float mult = 1f;

        // "Salvaging" skill states that in increases resources from "abandoned stations and other derelicts" so the effect is not applied
//        for (MutableStat.StatMod mod : fleet.getStats().getDynamic().getStat(Stats.SALVAGE_VALUE_MULT_FLEET_NOT_RARE).getFlatMods().values()) {
//            mult += mod.value;
//        }
        
        return retVal * mult;
    }
    public static float getSurveyBonus(CampaignFleetAPI fleet) {
        float retVal = Misc.getFleetwideTotalMod(fleet, Stats.getSurveyCostReductionId(Commodities.SUPPLIES), 0);

        // "Makeshift Equipment" skill states "-50% resources required to survey planets" so the effect is not applied
//        MutableFleetStatsAPI stats = fleet.getStats();
//        MutableStat stat = stats.getDynamic().getStat(Stats.SURVEY_COST_MULT);
//        for (MutableStat.StatMod mod : stat.getMultMods().values()) {
//            costMult.modifyMult(mod.source, mod.value, mod.desc);
//        }

        return retVal;
    }
    public static float getMiningStrength(CampaignFleetAPI fleet) {
        if(ModPlugin.NEX_IS_ACTIVE) return Nexerelin.getMiningStrength(fleet);
        else return getSalvageBonus(fleet);
    }
    public static void printPrices() {
        StringBuilder msg = new StringBuilder("ID               BASE             UNMD             SELL");
        String format = "%-16s %-16s %-16s %-16s";

        for(String id : Global.getSector().getEconomy().getAllCommodityIds()) {
            CommoditySpecAPI spec = Global.getSector().getEconomy().getCommoditySpec(id);

            msg.append(System.lineSeparator()).append(String.format(format, id, spec.getBasePrice(), spec.getUnmodifiedBasePrice(), spec.getSellPriceMult()));
        }
        Console.showMessage(msg.toString());
    }
}
