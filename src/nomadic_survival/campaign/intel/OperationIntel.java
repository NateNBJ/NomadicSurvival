package nomadic_survival.campaign.intel;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketConditionAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.BaseIntelPlugin;
import com.fs.starfarer.api.impl.campaign.procgen.ConditionGenDataSpec;
import com.fs.starfarer.api.impl.campaign.rulecmd.AddRemoveCommodity;
import com.fs.starfarer.api.ui.IntelUIAPI;
import com.fs.starfarer.api.ui.SectorMapAPI;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import com.fs.starfarer.api.util.Misc;
import com.thoughtworks.xstream.XStream;
import nomadic_survival.*;
import nomadic_survival.campaign.OperationInteractionDialogPlugin;
import nomadic_survival.integration.SecondInCommand;
import org.lwjgl.util.vector.Vector2f;

import java.awt.*;
import java.util.*;
import java.util.List;

import static nomadic_survival.OperationType.NO_CONDITION_REQUIRED;

public class OperationIntel extends BaseIntelPlugin {
    public static class Input {
        String commodityID;
        int countPerNormalBatch, countPerAbundantBatch;

        public String getCommodityID() {
            return commodityID;
        }
        public CommoditySpecAPI getCommodity() {
            return Global.getSector().getEconomy().getCommoditySpec(commodityID);
        }
        public int getCountPerBatch(boolean withAbundance) {
            return withAbundance ? countPerAbundantBatch : countPerNormalBatch;
        }

        public Input(String commodityID, int countPerNormalBatch, int countPerAbundantBatch) {
            this.commodityID = commodityID;
            this.countPerNormalBatch = countPerNormalBatch;
            this.countPerAbundantBatch = countPerAbundantBatch;
        }
    }
    public static final String TAG = "Planet Ops";
    public static final float CASUALTY_VARIANCE = 0.5f;
    public static final int BATCH_LIMIT = 50; // Triple digits can cause display issues, and 99 results in some values being impossible to select

    static final String
            INSTANCE_REGISTRY_KEY = "sun_ns_operationIntelRegistry",
            BTN_ID_GOTO = "gotoPlanet",
            BTN_ID_LAY_IN_COURSE = "layInCourse";
    static Map<String, List<OperationIntel>> INSTANCE_REGISTRY = new HashMap<>();

    public static boolean existsForPlanet(PlanetAPI planet) {
        return INSTANCE_REGISTRY.containsKey(planet.getId());
    }
    public static List<OperationIntel> getAllForPlanet(PlanetAPI planet) {
        if(!INSTANCE_REGISTRY.containsKey(planet.getId())) {
            INSTANCE_REGISTRY.put(planet.getId(), new ArrayList<OperationIntel>());
        }

        return INSTANCE_REGISTRY.get(planet.getId());
    }
    public static void loadInstanceRegistry() {
        INSTANCE_REGISTRY.clear();

        if(Global.getSector().getPersistentData().containsKey(INSTANCE_REGISTRY_KEY)) {
            INSTANCE_REGISTRY = (Map<String, List<OperationIntel>>)Global.getSector().getPersistentData().get(INSTANCE_REGISTRY_KEY);
        }
    }
    public static void saveInstanceRegistry() {
        Global.getSector().getPersistentData().put(INSTANCE_REGISTRY_KEY, INSTANCE_REGISTRY);
    }
    public static boolean isExtant() {
        return !INSTANCE_REGISTRY.isEmpty();
    }
    public static void configureXStream(XStream x) {
        x.alias("sun_ns_oi", OperationIntel.class);
        x.aliasAttribute(OperationIntel.class, "planet", "p");
        x.aliasAttribute(OperationIntel.class, "timestampOfLastVisit", "ts");
        x.aliasAttribute(OperationIntel.class, "abundancePerMonthFraction", "apm");
        x.aliasAttribute(OperationIntel.class, "abundanceAtLastVisit", "alv");
        x.aliasAttribute(OperationIntel.class, "abundanceCapacityFraction", "ac");
        x.aliasAttribute(OperationIntel.class, "excessStored", "e");
        x.aliasAttribute(OperationIntel.class, "isSkillRequired", "s");
    }
    public static List<OperationIntel> getAllUnknown() {
        List<OperationIntel> retVal = new ArrayList<>();

        for(List<OperationIntel> list : INSTANCE_REGISTRY.values()) {
            for(OperationIntel intel : list) {
                if(!Global.getSector().getIntelManager().hasIntel(intel)) retVal.add(intel);
            }
        }

        return retVal;
    }
    public static List<OperationIntel> getAll() {
        List<OperationIntel> retVal = new ArrayList<>();

        for(List<OperationIntel> list : INSTANCE_REGISTRY.values()) retVal.addAll(list);

        return retVal;
    }

    PlanetAPI planet;
    String typeID;
    long timestampOfLastVisit = Long.MIN_VALUE;
    int abundanceAtLastVisit = 0, excessStored = 0, opsPerformed = 0;
    float abundancePerMonthFraction = 0, abundanceCapacityFraction = 0;
    boolean isSkillRequired;

    transient boolean[] rareDropResults;
    transient float[] luckResults;

    void populateRareDropResults() {
        int seed = (planet.getId() + typeID).hashCode();
        Random rng = new Random(seed);
        OperationType type = getType();
        int successesThisBatch = 0;
        float batchSize = (1f / type.getRareOutputChance()) * 2f; // Each batch should have between 1 and 3 successes
        float nextBatchStart = batchSize;
        float average = 0.5f;
        float deviationThreshold = 1f;

        rareDropResults = new boolean[100 + rng.nextInt(100)];

        for (int i = 0; i < rareDropResults.length; ++i) {
            boolean success;

            // Consider overriding to ensure the RNG *seems* random
            if(successesThisBatch >= 3) success = false; // No more than 3 successes per batch
            else if(successesThisBatch <= 0 && i > nextBatchStart - 1f) success = true; // At least one success per batch
            else if(i > batchSize && Math.abs(type.getRareOutputChance() - average) > deviationThreshold) {
                // Ensure the actual average success rate is close to the expected success rate
                success = type.getRareOutputChance() - average > 0;
            } else success = rng.nextFloat() <= type.getRareOutputChance(); // Permit true RNG

            // Start the next batch, if necessary
            if(i > nextBatchStart) {
                nextBatchStart += batchSize;
                successesThisBatch = 0;
            }

            deviationThreshold = type.getRareOutputChance() * (0.05f + 0.2f * (1f - i / (float)rareDropResults.length));
            average += ((success ? 1 : 0) - average) / (i + 1f);
            successesThisBatch += success ? 1 : 0;
            rareDropResults[i] = success;
        }
    }

    public void register() {
        if(!INSTANCE_REGISTRY.containsKey(planet.getId())) {
            INSTANCE_REGISTRY.put(planet.getId(), new ArrayList<OperationIntel>());
        }

        INSTANCE_REGISTRY.get(planet.getId()).add(this);
    }
    public void unregister() {
        if(INSTANCE_REGISTRY.containsKey(planet.getId()) && INSTANCE_REGISTRY.get(planet.getId()).contains(this)) {
            INSTANCE_REGISTRY.get(planet.getId()).remove(this);
        }

        Global.getSector().getIntelManager().removeIntel(this);
    }

    public OperationType getType() {
        return OperationType.get(typeID);
    }
    public PlanetAPI getPlanet() {
        return planet;
    }
    public float getLYFromPlayer() {
        return Misc.getDistanceToPlayerLY(planet);
    }
    public float getLYFromDestination() {
        CampaignFleetAPI pf = Global.getSector().getPlayerFleet();
//        SectorEntityToken target = pf.getInteractionTarget();
//        SectorEntityToken target = Global.getSector().getCampaignUI().getCurrentCourseTarget();
        SectorEntityToken target = Global.getSector().getUIData().getCourseTarget();
//
//
//
        if(target == null) return getLYFromPlayer();
//        runcode Console.showMessage(Global.getSector().getUIData().getCourseTarget());
        return Misc.getDistanceLY(
                target.getLocationInHyperspace(),
//                Util.getFinalDestinationLocation(),
                planet.getLocationInHyperspace());
    }
    public float getLYFromRoute() {
        CampaignFleetAPI pf = Global.getSector().getPlayerFleet();
//        SectorEntityToken target = pf.getInteractionTarget();
//        SectorEntityToken target = Global.getSector().getCampaignUI().getCurrentCourseTarget();
        SectorEntityToken target = Global.getSector().getUIData().getCourseTarget();
//        Global.getSector().getCampaignUI()
//                Global.getSector().getPlayerFleet().getMoveDestination(),

        if(target == null) return getLYFromPlayer();

        Vector2f closestPointToRoute = Misc.closestPointOnSegmentToPoint(
                pf.getLocationInHyperspace(),
                target.getLocationInHyperspace(),
                planet.getLocationInHyperspace()
        );

        return Misc.getDistanceLY(closestPointToRoute, planet.getLocationInHyperspace());
    }
    public boolean isPlanetColonized() {
        return planet.getMarket() != null && planet.getMarket().isInEconomy();
    }
    public boolean isAbundanceConsumedByOtherSource() {
        return false;
//        return isPlanetClaimedByNPC() || isPlanetColonized();
    }
    public boolean isPlanetClaimedByNPC() {
        return Util.isPlanetClaimedByNPC(planet);
    }
    public boolean isColonyStorageAvailable() {
        MarketAPI market = planet.getMarket();

        return market != null && Misc.playerHasStorageAccess(market);
    }
    public boolean isCurrentlyAvailable() {
        return !isCompletelyDepleted() || getExcessStored() > 0;
    }
    public boolean isSkillRequired() {
        return isSkillRequired && ModPlugin.ENABLE_SKILL_REQUIREMENTS;
    }
    public boolean isRequiredSkillKnown() {
        if(!isSkillRequired()) {
            return true;
        } else if(ModPlugin.SIC_IS_ACTIVE) {
            return SecondInCommand.isAptitudeInEffect(getType().getSkillReqID());
        } else {
            float skillLevel = Global.getSector().getPlayerStats().getSkillLevel(getType().getSkillReqID());

            return skillLevel > 0;
        }
    }
    public String getRequiredSkillName() {
        String skillID = getType().getSkillReqID();

        if(skillID.isEmpty()) return "None";
        else if(ModPlugin.SIC_IS_ACTIVE) return SecondInCommand.getAptitudeName(skillID);
        else return Global.getSettings().getSkillSpec(skillID).getName();
    }
    public int getAbundancePerMonth() {
        float retVal = abundancePerMonthFraction * getType().getMaxAbundancePerMonth();

        return (int)retVal;
    }
    public int getAbundanceAtLastVisit() {
        return abundanceAtLastVisit;
    }
    public int getAbundanceCapacity() {
        float retVal = abundanceCapacityFraction * getType().getMaxAbundance();

        return (int)Math.floor(retVal / (float)getType().getOutputCountPerBatch()) * getType().getOutputCountPerBatch();
    }
    public double getCostMultiplier(float hazardScale, boolean withAbundance) {
        double haz = planet.getMarket().getHazardValue();
        double retVal = 1 + (haz - 1) * getType().getHazardScale() - getType().getHazardReduction();

        if(retVal > 1) retVal = 1 + (retVal - 1) * hazardScale;

        if(withAbundance && getType().isAbundancePotentiallyRelevant()) retVal *= getType().getAbundanceCostMult();

        return Math.max(0, retVal);
    }
    public int getInputValuePerBatch(float hazardScale, boolean withAbundance) {
        double retVal = 0;

        if(getType().isAbundanceRequired()) withAbundance = true;

        for (Input input : getInputs(hazardScale)) {
            double val = input.getCountPerBatch(withAbundance) * (double)input.getCommodity().getBasePrice();

            if(getType().isRiskyForPersonnel() && input.getCommodity().isPersonnel()) {
                val *= getCasualtyChance(hazardScale, withAbundance);
            }

            retVal += val;
        }

        return (int)retVal;
    }
    public float getLuckForOp(int opNumber) {
        if(luckResults == null) {
            int seed = (planet.getId() + typeID).hashCode();
            Random rng = new Random(seed);
            OperationType type = getType();
            float average = 0.5f;
            float deviationThreshold = 1f;

            luckResults = new float[100 + rng.nextInt(100)];

            for (int i = 0; i < luckResults.length; ++i) {
                float result = rng.nextFloat();
                float diff = average - 0.5f;

                // Ensure the actual average is close to the expected average
                if(i > 5 && Math.abs(diff) > deviationThreshold) {
                    if(diff < 0f && result < 0.5f) result += 0.5f;
                    else if(diff > 0 && result > 0.5f) result -= 0.5f;
                }

                deviationThreshold = 0.01f + 0.12f * (1f - i / (float)luckResults.length);
                average += (result - average) / (i + 1f);
                luckResults[i] = result;

                // TODO remove this stuff
//                StringBuilder sb = new StringBuilder();
//
//                for(float n = 0.05f; n < result; n += 0.1f) {
//                    sb.append("|");
//                }
//
//                Console.showMessage(sb);
//                Console.showMessage((int)(average * 100) + "");
            }

//            Console.showMessage("Average: " + average);
        }

        return luckResults[opNumber % luckResults.length];
    }
    public float getProfitability(boolean withAbundance) {
        float hazScale = getType().getHazardEffectScalar(Global.getSector().getPlayerFleet());
        return getProfitability(withAbundance, hazScale);
    }
    public float getProfitability(boolean withAbundance, float withHazardScale) {
        if(getType().isRefitOp()) {
            return 1;
        } else if(getType().isRecycleOp()) {
            float divisor = (float)getCostMultiplier(withHazardScale, withAbundance);

            return divisor <= 0 ? Float.POSITIVE_INFINITY : 1f / divisor - 1;
        } else {
            int inVal = getInputValuePerBatch(withHazardScale, withAbundance && !isNonRenewableAbundanceDepleted());

            return inVal <= 0 ? Float.POSITIVE_INFINITY : getType().getOutputValuePerBatch() / (float) inVal - 1;
        }
    }
    public float getCasualtyChance(float hazardScale, boolean withAbundance) {
        if(!getType().isRiskyForPersonnel()) return 1f;

        float inVal = 0, pplVal = 0;
        float abundanceMult = withAbundance && getType().isAbundancePotentiallyRelevant() ? getType().getAbundanceCostMult() : 1f;
        float goalCostNoHazard = getType().getOutputValuePerBatch() * abundanceMult;
        float goalCostFullHazard = (float)(getType().getOutputValuePerBatch() * getCostMultiplier(1f, withAbundance));
        float goalCost = Math.min(goalCostNoHazard, goalCostFullHazard);

        // TODO fix hazardScale having no effect with default hazard effects below 1
        if(goalCostFullHazard > goalCostNoHazard) goalCost += (goalCostFullHazard - goalCostNoHazard) * hazardScale;
//        else goalCost += (goalCostFullHazard - goalCostNoHazard) * (1f - hazardScale);

        for(Input in : getInputs(hazardScale)) {
            float val = in.getCommodity().getBasePrice() * in.getCountPerBatch(withAbundance);
            if(in.getCommodity().isPersonnel()) pplVal += val;
            else inVal += val;
        }

        return pplVal <= 0 || goalCost < inVal ? 0 : (goalCost - inVal) / pplVal;
    }
    public String getCasualtyChanceString(float hazardScale, boolean withAbundance) {
        return (int)(getCasualtyChance(hazardScale, withAbundance) * 1000f) / 10f + "%";
    }
    public String getSurvivalRateString(float hazardScale, boolean withAbundance) {
        float rate = 1f - getCasualtyChance(hazardScale, withAbundance);

        return (int)(rate * 1000f) / 10f + "%";
    }
    public String getProfitabilityString(float withHazardScale, boolean withAbundance) {
        int profit = (int)(getProfitability(withAbundance, withHazardScale) * 100f);
        return profit == Integer.MAX_VALUE ? "High" : (profit > 0 ? "+" : "") + profit + "%";
    }
    public int getCurrentAbundance() {
        float monthsSinceLastVisit = Global.getSector().getClock().getElapsedDaysSince(timestampOfLastVisit) / 30f;

        return !isAbundanceConsumedByOtherSource()
                ? (int)Math.min(getAbundanceCapacity(), abundanceAtLastVisit + monthsSinceLastVisit * getAbundancePerMonth())
                : 0;
    }
    public int getCurrentAbundanceBatches() {
        return (int)Math.floor(getCurrentAbundance() / (float)getType().getOutputCountPerBatch());
    }
    public ConditionAdjustments getConditionAdjustments() {
        String conditionID = "";
        String requiredGroup = getType().getRequiredConditionGroup();

        if(requiredGroup.equals(NO_CONDITION_REQUIRED) || requiredGroup.isEmpty())
            return ConditionAdjustments.get(NO_CONDITION_REQUIRED);

        for(MarketConditionAPI mc : planet.getMarket().getConditions()) {
            ConditionGenDataSpec spec = mc.getGenSpec();

            if(spec != null && spec.getGroup() != null && spec.getGroup().equals(requiredGroup)) {
                return ConditionAdjustments.get(mc.getId());
            }
        }

        return ConditionAdjustments.get(conditionID);
    }
    public boolean isPlanetSurveyed() {
        return planet.getMarket().getSurveyLevel() == MarketAPI.SurveyLevel.FULL;
    }
    public boolean isAbundanceRelevant() {
        return abundanceCapacityFraction > 0 && (abundanceAtLastVisit > 0 || getAbundancePerMonth() > 0);
    }
    public boolean isAbundanceAvailable() {
        return getCurrentAbundanceBatches() > 0;
    }
    public boolean isHazardRelevant() {
        return (int)((planet.getMarket().getHazardValue() - 1) * 100 * getType().getHazardScale()) != 0
                && !isCompletelyDepleted();
    }
    public boolean isNonRenewableAbundanceDepleted() {
        return abundanceCapacityFraction <= 0 || (abundanceAtLastVisit <= 0 && getAbundancePerMonth() <= 0);
    }
    public boolean isCompletelyDepleted() {
        return getType().isAbundanceRequired() && isNonRenewableAbundanceDepleted() && getExcessStored() <= 0;
    }
    public boolean isNotYetVisited() {
        return timestampOfLastVisit == Long.MIN_VALUE;
    }
    public boolean isFirstTimeVisitRewardAvailable() {
        return isNotYetVisited() && (getType().getOccurrenceLimit() == 1 || getType().getFirstVisitData() > 0);
    }
    public int getDespoilYield() {
        return (int)(getType().getDespoilYieldMult() * getCurrentAbundance());
    }
    public boolean isDispoilable() {
        return getType().getDespoilYieldMult() > 0 && getCurrentAbundance() > 0;
    }
    public int getExcessStored() {
        return excessStored;
    }
    public void setExcessStored(int excess) { excessStored = excess; }
    public int getOpsPerformed() { return opsPerformed; }
    public void incrementOpsPerformed(int numberOfOps) { opsPerformed += numberOfOps; }
    public void retrieveExcess(TextPanelAPI text, OperationInteractionDialogPlugin dialog) {
        int gained = getExcessStored();

        setExcessStored(0);
        receiveOutput(text, gained, 0, dialog);
    }
    public void receiveOutput(TextPanelAPI text, int gained, int batchesPerformed, OperationInteractionDialogPlugin dialog) {
        CargoAPI cargo = dialog.getCargo(true);
        OperationType type = getType();
        CommoditySpecAPI output = type.getOutput();
        float cap = cargo.getSpaceLeft();
        float spacePerUnit = 1;
        float spaceRequired;
        int stored = 0;
        String outputName = output.getLowerCaseName();
        String unitsOrNot = output.isPersonnel() ? "%s " : "%s units of ";
        String message = "ERROR";

        if(cargo.getFleetData() == null) cap = Float.MAX_VALUE;
        else if(output.isPersonnel()) cap = cargo.getFreeCrewSpace();
        else if(output.isFuel()) cap = cargo.getFreeFuelSpace();
        else spacePerUnit = output.getCargoSpace();

        spaceRequired = gained * spacePerUnit;

        if(spaceRequired > cap && cap > 0 && spacePerUnit > 0) {
            stored = (int)((gained - cap) / spacePerUnit);

            if(isColonyStorageAvailable()) {
                CargoAPI storage = getPlanet().getMarket().getSubmarket(Submarkets.SUBMARKET_STORAGE).getCargo();
                storage.addCommodity(type.getOutputID(), stored);
                message = " were sent to colony storage due to insufficient fleet storage capacity.";
            } else {
                setExcessStored(stored);
                message = " were left behind after the operation due to insufficient storage capacity.";
            }

            gained -= stored;
        }

        Util.adjustCommodityWithMessage(type.getOutputID(), gained, cargo, text);
        checkForRareDrops(text, batchesPerformed, cargo);

        if(stored > 0) text.addPara(unitsOrNot + outputName + message, Misc.getHighlightColor(), "" + stored);
    }
    public void checkForRareDrops(TextPanelAPI text, int batchesPerformed, CargoAPI cargo) {
        OperationType type = getType();

        if(type.isRareOutputSource() && batchesPerformed > 0) {
            int rareDrops = 0;

            if(rareDropResults == null) populateRareDropResults();

            if(type.getRareOutputId().equals(Commodities.AI_CORES)) {
                int gamma = 0, beta = 0, alpha = 0;

                for(int i = opsPerformed; i < opsPerformed + batchesPerformed; ++i) {
                    if(rareDropResults[i % rareDropResults.length]) {
                        float luck = getLuckForOp(i);

                        if(luck > 0.95f) ++alpha;
                        else if(luck > 0.75f) ++beta;
                        else ++gamma;
                    }
                }

                if(gamma > 0) Util.adjustCommodityWithMessage("gamma_core", gamma, cargo, text);
                if(beta > 0) Util.adjustCommodityWithMessage("beta_core", beta, cargo, text);
                if(alpha > 0) Util.adjustCommodityWithMessage("alpha_core", alpha, cargo, text);
            } else {
                for(int i = opsPerformed; i < opsPerformed + batchesPerformed; ++i) {
                    rareDrops += rareDropResults[i % rareDropResults.length] ? 1 : 0;
                }

                if(rareDrops > 0) {
                    if(type.isRareOutputSpecial()) {
                        cargo.addSpecial(new SpecialItemData(type.getRareOutputId(), null), rareDrops);
                        CargoStackAPI stack = Global.getFactory().createCargoStack(CargoAPI.CargoItemType.SPECIAL,
                                new SpecialItemData(type.getRareOutputId(), null), null);
                        stack.setSize(rareDrops);
                        AddRemoveCommodity.addStackGainText(stack, text);
                    } else Util.adjustCommodityWithMessage(type.getRareOutputId(), rareDrops, cargo, text);
                }
            }
        }
    }
    public List<Input> getInputs() {
        CampaignFleetAPI pf = Global.getSector().getPlayerFleet();

        return getInputs(getType().getHazardEffectScalar(pf));
    }
    public List<Input> getInputs(float hazardScale) {
        List<Input> retVal = new ArrayList<>(getType().getInputs().size());
        double multNormal = getCostMultiplier(getType().isRiskyForPersonnel() ? 1f : hazardScale, false);
        double multAbundant = getCostMultiplier(getType().isRiskyForPersonnel() ? 1f : hazardScale, true);
        int matValNormal = 0, valGoalNormal = (int) (multNormal * getType().getOutputValuePerBatch());
        int matValAbundant = 0, valGoalAbundant = (int) (multAbundant * getType().getOutputValuePerBatch());
        int valDiff;

        if(getType().isRiskyForPersonnel()) {
            float personnelVal = 0;

            for(OperationType.Input baseInput : getType().getInputs()) {
                int countNormal = Math.max(0, Math.round(baseInput.getBaseCountPerBatch()));
                int countAbundant = Math.max(0, Math.round(baseInput.getBaseCountPerBatch() * getType().getAbundanceCostMult()));

                retVal.add(new Input(baseInput.getCommodityID(), countNormal, countAbundant));

                if(baseInput.isPersonnel()) {
                    personnelVal += baseInput.getCommodity().getBasePrice();
                } else {
                    matValNormal += (int)(countNormal * baseInput.getCommodity().getBasePrice());
                    matValAbundant += (int)(countAbundant * baseInput.getCommodity().getBasePrice());
                }
            }

            // Value of personnel risked should be high enough for 50% casualties to cost more than the output value
            int personnelCountAbundant = Math.max(0, (int)Math.ceil((valGoalAbundant - matValAbundant) * 2 / personnelVal));
            int personnelCountNormal = Math.max(0, (int)Math.ceil((valGoalNormal - matValNormal) * 2 / personnelVal));

            for(Input input : retVal) {
                if(input.getCommodity().isPersonnel()) {
                    input.countPerAbundantBatch = personnelCountAbundant;
                    input.countPerNormalBatch = personnelCountNormal;
                }
            }

        } else {
            Input cheapestInput = null;

            for(OperationType.Input baseInput : getType().getInputs()) {
                int countNormal = (int) Math.max(0, Math.round(multNormal * baseInput.getBaseCountPerBatch()));
                int countAbundant = (int) Math.max(0, Math.round(multAbundant * baseInput.getBaseCountPerBatch()));
                Input input = new Input(baseInput.getCommodityID(), countNormal, countAbundant);

                retVal.add(input);
                matValNormal += (int)(countNormal * baseInput.getCommodity().getBasePrice());
                matValAbundant += (int)(countAbundant * baseInput.getCommodity().getBasePrice());

                if(cheapestInput == null || input.getCommodity().getBasePrice() < cheapestInput.getCommodity().getBasePrice()) {
                    cheapestInput = input;
                }
            }

            valDiff = Math.max(0, valGoalNormal - matValNormal);
            cheapestInput.countPerNormalBatch += (int)Math.ceil(valDiff / cheapestInput.getCommodity().getBasePrice());
            cheapestInput.countPerNormalBatch = Math.max(0, cheapestInput.countPerNormalBatch);

            valDiff = Math.max(0, valGoalAbundant - matValAbundant);
            cheapestInput.countPerAbundantBatch += (int)Math.ceil(valDiff / cheapestInput.getCommodity().getBasePrice());
            cheapestInput.countPerAbundantBatch = Math.max(0, cheapestInput.countPerAbundantBatch);
        }

        return retVal;
    }
    public boolean isCrewAnInput(boolean withAbundance) {
        for(Input in : getInputs(1f)) {
            if(in.getCountPerBatch(withAbundance) > 0 && in.getCommodityID().equals(Commodities.CREW)) {
                return true;
            }
        }

        return false;
    }
    public void adjustAbundance(int adjustment) { abundanceAtLastVisit += adjustment; }
    public void showVisitDescription(TextPanelAPI text) {
        float monthsSinceLastVisit = Global.getSector().getClock().getElapsedDaysSince(timestampOfLastVisit) / 30f;

        abundanceAtLastVisit = getCurrentAbundance();

        if(isNotYetVisited()) {
            text.addPara(getType().getIntroProse());

            if(getType().getFirstVisitData() > 0) {
                CargoAPI cargo = Global.getSector().getPlayerFleet().getCargo();
                CommoditySpecAPI dataSpec = Global.getSector().getEconomy().getCommoditySpec(ModPlugin.DATA_COMMODITY_ID);

                Util.adjustCommodityWithMessage(ModPlugin.DATA_COMMODITY_ID, getType().getFirstVisitData(), cargo, text);

                Global.getSoundPlayer().playUISound(dataSpec.getSoundIdDrop(), 1, 1);
            }

            if(getType().getOccurrenceLimit() == 1) {
                Global.getSector().getPlayerStats().addStoryPoints(1, text, false);
            }
        } else {
            String para;

            if(isCompletelyDepleted()) {
                para = "It is no longer possible to acquire " + getType().getOutputName() + " here"
                        + (getExcessStored() > 0 ? ", other than what was previously left behind." : ".");
            } else {
                para = getType().getIntroProse();
            }

            if(monthsSinceLastVisit > 1
                    && (!getType().isAbundanceRequired() || isAbundanceAvailable())
                    && getType().getStillAvailableProse() != null
                    && !getType().getStillAvailableProse().isEmpty()) {

                para += " " + getType().getStillAvailableProse() + ".";
            }

            text.addPara(para);
        }

        timestampOfLastVisit = Global.getSector().getClock().getTimestamp();
    }
    public void despoil() {
        adjustAbundance(-getCurrentAbundance());

        if(getType().isRegenPreventedByDespoiling()) {
            abundancePerMonthFraction = 0;
        }
    }
    public void incurRepHitIfTrespass(TextPanelAPI text) {
        if(isPlanetColonized()) {
            FactionAPI claimant = planet.getFaction();

            if (!claimant.isPlayerFaction() && claimant != Misc.getCommissionFaction()) {
                CoreReputationPlugin.CustomRepImpact impact = new CoreReputationPlugin.CustomRepImpact();
                impact.delta = Global.getSector().getPlayerFleet().isTransponderOn() ? -0.05f : -0.01f;

                if (impact.delta != 0 && !claimant.isNeutralFaction()) {
                    Global.getSector().adjustPlayerReputation(
                            new CoreReputationPlugin.RepActionEnvelope(CoreReputationPlugin.RepActions.CUSTOM,
                                    impact, null, text, true, true),
                            claimant.getId());
                }
            }
        }
    }
    public void addToIntelManager(boolean markAsNew) {
        addToIntelManager(markAsNew, true, null);
    }
    public void addToIntelManager(boolean markAsNew, boolean forceNoMessage, TextPanelAPI text) {
        IntelManagerAPI mgr = Global.getSector().getIntelManager();

        if(!mgr.hasIntel(this)) {
            mgr.addIntel(this, forceNoMessage, text);

            if(markAsNew) setNew(true);

            if (!mgr.hasIntelOfClass(SearchIntel.class)) {
                SearchIntel search = new SearchIntel();
                search.setNew(false);
                mgr.addIntel(search, true);
            }

            if(mgr.getIntelCount(OperationIntel.class, true) == 32) {
                CampaignScript.notifyAboutSearchIntel();
            }
        }
    }
    public void showRareFindMessageIfNecessary(Object info) {
        if(getType().isRareOutputSource()) {
            String findChance = (int) (getType().getRareOutputChance() * 100) + "%";
            String findOrYield = getType().isAnyInputPersonnel() ? "find" : "yield";
            String msg = "There is also a %s chance for each " + getType().getBatchName() + " to " + findOrYield + " %s.";

            if(info instanceof TooltipMakerAPI) {
                ((TooltipMakerAPI)info).addPara(msg, 10, Misc.getHighlightColor(), findChance, getType().getRareOutputName());
            } else if(info instanceof TextPanelAPI) {
                ((TextPanelAPI)info).addPara(msg, Misc.getHighlightColor(), findChance, getType().getRareOutputName());
            } else throw new RuntimeException("Invalid argument type provided: " + info.getClass());
        }
    }
    public void removeSkillRequirement() {
        isSkillRequired = false;
    }
    public TooltipMakerAPI showSkillInfoIfRelevant(TooltipMakerAPI info, ListInfoMode mode) {
        if(mode == ListInfoMode.IN_DESC) info.setParaSmallInsignia();

        boolean showBypassInfo = mode == ListInfoMode.INTEL && !isRequiredSkillKnown() && getType().isSkillBypassAvailable();

        if(isSkillRequired()) {
            String para = getType().getSkillReqExcuse() + ". ";
            String skillName;
            Color hl;

            if(ModPlugin.SIC_IS_ACTIVE) {
                if(isRequiredSkillKnown()) para += "%s aptitude makes it possible to ";
                else para += "%s aptitude is required to ";

                skillName = getRequiredSkillName();
                hl = SecondInCommand.getAptitudeColor(getType().getSkillReqID());
            } else {
                if(isRequiredSkillKnown()) {
                    para += "Your proficiency in %s makes it possible to ";
                    hl = Misc.getHighlightColor();
                } else {
                    para += "Proficiency in %s is required to ";
                    hl = Misc.getNegativeHighlightColor();
                }

                skillName = getRequiredSkillName().toLowerCase();
            }

            para += getType().getShortName().toLowerCase() + " on this planet.";

            if(showBypassInfo) {
                para += " Alternatively, you could permanently enable this operation by "
                        + getType().getSkillBypassExplanation() + ". Required resources:";
            }

            info.addPara(para, mode == ListInfoMode.IN_DESC ? 0 :10, Misc.getTextColor(), hl, skillName);

            if(showBypassInfo) {
                CargoAPI bypassCost = Global.getFactory().createCargo(true);
                String[] res = getType().getSkillBypassRes();
                int[] quant = getType().getSkillBypassQuantities();

                for(int i = 0; i < res.length; ++i) {
                    bypassCost.addCommodity(res[i], quant[i]);
                }

                info.showCargo(bypassCost, 4, false, 5);
            }
        }

        return info;
    }
    public TooltipMakerAPI showAbundanceInfoIfRelevant(TooltipMakerAPI info, ListInfoMode mode) {
        if(mode == ListInfoMode.IN_DESC) info.setParaSmallInsignia();

        if(isAbundanceRelevant()) {
            String para = "", available = "", efficiency = "", regen = "", cap = "";

            if(isAbundanceAvailable()) {
                para = "Up to %s ";
                available += getCurrentAbundanceBatches() * getType().getOutputCountPerBatch();
            } else {
                para = "%sNo more ";
            }

            if(getAbundancePerMonth() > 0) {
                para = "Currently, " + para.toLowerCase();
            }

            para += getType().getOutputName() + " can be acquired here";

            if(!getType().isAbundanceRequired()) {
                para += !isAbundanceAvailable() ? " at reduced%s " : " at roughly %s ";
                para += getType().isRisky() ? "risk" : "cost";
                efficiency = getCostMultiplier(1f, true) > 0
                        ? (int)(getType().getAbundanceCostMult() * 100) + "%"
                        : "no";

                if(!isAbundanceAvailable()) efficiency = "";
            } else {
                para += "%s";
            }

            if(getAbundancePerMonth() > 0) {
                para += ". Each month up to %s more may become available, up to a limit of %s";
                regen += getAbundancePerMonth();
                cap += getAbundanceCapacity();
            }

            info.addPara(para + ".", mode == ListInfoMode.IN_DESC ? 0 :10, Misc.getTextColor(),
                    Misc.getHighlightColor(), available, efficiency, regen, cap);
        }

        return info;
    }
    public TooltipMakerAPI showHazardCostAdjustment(TooltipMakerAPI info, ListInfoMode mode) {
        if(mode == ListInfoMode.IN_DESC) info.setParaSmallInsignia();

        if(isHazardRelevant()) {
            float adjustment = (planet.getMarket().getHazardValue() - 1) * 100 * getType().getHazardScale();
            String adjustStr = Misc.getRoundedValueMaxOneAfterDecimal(Math.abs(adjustment)) + "%";
            String hazRating = (int)(planet.getMarket().getHazardValue() * 100) + "%";
            info.addPara("Losses are " + (adjustment > 0 ? "increased by at least" : "decreased by up to") +
                            " %s due to the planet's hazard rating of %s.",
                    mode == ListInfoMode.IN_DESC ? 0 :10, Misc.getHighlightColor(), adjustStr,
                    hazRating);
        }

        return info;
    }
    public TooltipMakerAPI showExchangeInfo(TooltipMakerAPI info) {
        CargoAPI cargo = Global.getSector().getPlayerFleet().getCargo();
        Color hlNeg = Misc.getNegativeHighlightColor();
        Color hl = Misc.getHighlightColor();
        Color hlGray = Misc.getGrayColor();
        String outputName = getType().getOutputName();

        if(getType().isRefitOp()) {
            info.addPara("An abandoned shipyard on this planet allows you to freely refit your ships and install " +
                    "hull modifications that would normally require a spaceport.", 10);
        } else if(getType().isRecycleOp()) {
            info.addPara(Misc.ucFirst(outputName) + " may be reclaimed worth up to %s of the recycled resources.", 10,
                    hl, (int)(getProfitability(true) * 100 + 100) + "%");
            info.addPara("Resources that may be recycled:", 10);
            info.setBulletedListMode("    - ");
            info.setTextWidthOverride(LIST_ITEM_TEXT_WIDTH);

            for (OperationType.Input input : getType().getInputs()) {
                info.addPara(input.getCommodity().getName(), 0);
            }

            info.setBulletedListMode(null);
            info.setTextWidthOverride(0);

            showHazardCostAdjustment(info, ListInfoMode.INTEL);

            if(getType().isRareOutputSource()) {
                String findChance = (int) (getType().getRareOutputChance() * 100) + "%";

                info.addPara("There is also a %s chance to recover %s for every 5,000 credits worth of materials recycled.", 10,
                        Misc.getHighlightColor(), findChance, getType().getRareOutputName());
            }
        } else {
            info.addPara("Expected outcome for each " + getType().getBatchName() + ":", 10);
            info.setBulletedListMode("    - ");
            info.setTextWidthOverride(LIST_ITEM_TEXT_WIDTH);
            info.addPara("Gain %s " + outputName + " worth %s", 0, Misc.getPositiveHighlightColor(),
                    getType().getOutputCountPerBatch() + "", Misc.getDGSCredits(getType().getOutputValuePerBatch()));

            for (Input input : getInputs()) {
                boolean personnelRisc = getType().isRiskyForPersonnel() && input.getCommodity().isPersonnel();
                String para = personnelRisc ? "Risk %s " : "Lose %s ";
                int low = input.getCountPerBatch(true);
                int high = input.getCountPerBatch(false);

                if (getType().isAbundanceRequired()) low = low;
                else if (isAbundanceRelevant() && low != high) para += "or %s ";
                else low = high;

                if (low >= 0 || (high > 0 && isAbundanceRelevant())) {
                    String haveHl = "(" + (int) cargo.getCommodityQuantity(input.getCommodityID()) + ")";
                    Color hlColor = personnelRisc ? Misc.getHighlightColor() : hlNeg;

                    para += input.getCommodity().getLowerCaseName() + " %s";

                    if (low == high || getType().isAbundanceRequired() || !isAbundanceRelevant()) {
                        info.addPara(para, 0, new Color[]{ hlColor, hlGray}, low + "", haveHl);
                    } else {
                        info.addPara(para, 0, new Color[] { hlColor, hlColor, hlGray }, low + "", high + "", haveHl);
                    }
                }
            }

            info.setBulletedListMode(null);
            info.setTextWidthOverride(0);

//            if(getType().isRiskyForPersonnel()) {
//                String minSurvival = getSurvivalRateString(1, false);
//                String maxSurvival = getSurvivalRateString(BATCH_LIMIT, true);
//
//                info.addPara("Expected survival rate: %s" + (minSurvival.equals(maxSurvival) ? "" : " to %s"),
//                        10, hl, minSurvival, maxSurvival);
//            }

            String para = "The total value of losses are expected to be %s";
            int low = getInputValuePerBatch(getType().getMinHazardScalar(), true);
            int high = getInputValuePerBatch(1f, false);

            if(getType().isCostVariableBasedOnFleetCapability() && low != high) {
                para += " to %s per " + getType().getBatchName() + ", depending on your fleet's %s";

                if(getType().isAbundanceRequired()) {
                    high = getInputValuePerBatch(1f, true);
                } else if(isAbundanceRelevant()) {
                    para += " and whether the " + outputName + " can be acquired at reduced risk";
                } else {
                    low = getInputValuePerBatch(getType().getMinHazardScalar(), false);
                }

                para += ". With your current fleet configuration the estimated expense is %s";
            } else {
                if(getType().isAbundanceRequired()) {
                    para += " per " + getType().getBatchName();
                } else if(isAbundanceRelevant() && low != high) {
                    para += " or %s per " + getType().getBatchName() + ", depending on whether the " + outputName
                            + " can be acquired at reduced " + (getType().isRisky() ? "risk" : "cost");
                } else {
                    low = getInputValuePerBatch(1f, false);
                    para += " per " + getType().getBatchName();
                }
            }

            if (low > 0 || (high > 0 && isAbundanceRelevant())) {
                float hazScale = getType().getHazardEffectScalar(Global.getSector().getPlayerFleet());
                int current = getInputValuePerBatch(hazScale, isAbundanceAvailable());
                info.addPara(para + ".", 10, hl, Misc.getDGSCredits(low), Misc.getDGSCredits(high),
                        getType().getHazardReductionType().getDescription(), Misc.getDGSCredits(current));

//                showHazardCostAdjustment(info, ListInfoMode.INTEL);
            }

            showRareFindMessageIfNecessary(info);
        }

        return info;
    }

    public OperationIntel(OperationType type, PlanetAPI planet, Random rand) {
        this.typeID = type.getId();
        this.planet = planet;
        this.isSkillRequired = getType().getSkillReqChance() > rand.nextFloat();

        if(getType().isAbundancePotentiallyRelevant()) {
            ConditionAdjustments ca = getConditionAdjustments();
            int incrementCount = 5;
            int min, max;

            if(getType().getMaxAbundancePerMonth() > 0) {
                min = getType().isAbundanceRequired() && getType().getMinAbundancePerMonth() <= 0 ? 2
                        : Math.min(Math.max((int) (5f * (getType().getMinAbundancePerMonth() / (float) getType().getMaxAbundancePerMonth())), 0), 5);
                max = (int) Math.max(min, incrementCount * ca.getAbundancePerMonthCap());
                abundancePerMonthFraction = (min + rand.nextInt(max - min + 1)) / (float) incrementCount;
            }

            if(getType().getMaxAbundance() > 0) {
                min = getType().isAbundanceRequired() && getType().getMinAbundance() <= 0 ? 2
                        : Math.min(Math.max((int) (5f * (getType().getMinAbundance() / (float) getType().getMaxAbundance())), 0), 5);
                max = (int) Math.max(min, incrementCount * ca.getAbundanceCapacityCap());
                abundanceCapacityFraction = (min + rand.nextInt(max - min + 1)) / (float) incrementCount;
            }

            abundanceAtLastVisit = isAbundanceConsumedByOtherSource() ? 0 : getAbundanceCapacity();
        }

        setNew(false);
        register();
        getType().incrementOccurrenceCount();
    }

    @Override
    public String getSmallDescriptionTitle() {
        return getType().getPlaceName();
    }

    @Override
    public void createIntelInfo(TooltipMakerAPI info, ListInfoMode mode) {
        float pad = 3f;
        float opad = 10f;
        Color titleColor = isCurrentlyAvailable()
                ? Global.getSector().getPlayerFaction().getBaseUIColor()
                : Misc.getGrayColor();
        Color tc = mode == ListInfoMode.INTEL ? Misc.getGrayColor() : Misc.getTextColor();
        float initPad = (mode == ListInfoMode.IN_DESC) ? opad : pad;
        boolean showLocalInfo = Global.getSector().getCurrentLocation() == planet.getContainingLocation()
                && mode == ListInfoMode.INTEL;

        info.addPara(getSmallDescriptionTitle(), titleColor, 0f);

        info.setBulletedListMode("    - ");
        info.setTextWidthOverride(LIST_ITEM_TEXT_WIDTH);


        Color clr = Misc.getHighlightColor();


//        float dist = getLYFromPlayer();
//        info.addPara("Distance: %s" + (dist == 0 ? "" : " LY"), pad, tc, clr, dist == 0 ? "In system" : (int)dist + "");

        if(!isPlanetSurveyed()) {
            info.addPara(planet.getName() + ", " + planet.getTypeNameWithWorldLowerCase(), planet.getSpec().getIconColor(), pad);
            info.addPara("Not yet surveyed", Misc.getNegativeHighlightColor(), pad);
        } else if(!isRequiredSkillKnown()) {
            if(ModPlugin.SIC_IS_ACTIVE) {
                info.addPara("Requires %s aptitude", pad, Misc.getNegativeHighlightColor(),
                        SecondInCommand.getAptitudeColor(getType().getSkillReqID()), getRequiredSkillName());
            } else info.addPara("Requires " + getRequiredSkillName(), Misc.getNegativeHighlightColor(), pad);
        } else {
            if(showLocalInfo) {
                info.addPara(planet.getName() + ", " + planet.getTypeNameWithWorldLowerCase(), planet.getSpec().getIconColor(), pad);
            }

            if(!getType().isRefitOp()) {
                int profit = (int)(getProfitability(true) * 100f);
                String profitStr = profit == Integer.MAX_VALUE ? "High" : (profit > 0 ? "+" : "") + profit + "%";

                if (profit == 0) clr = Misc.getGrayColor();
                else if (profit < 0) clr = Misc.getNegativeHighlightColor();

                info.addPara("Profitability: %s", pad, tc, clr, profitStr);
            }
        }

        if(showLocalInfo) {
            clr = Misc.getHighlightColor();
            float dist = Misc.getDistance(planet, Global.getSector().getPlayerFleet()) / 2000f;
            info.addPara("Distance: %s", pad, tc, clr, "" + Misc.getRoundedValueMaxOneAfterDecimal(dist));
        }
    }

    @Override
    public void createSmallDescription(TooltipMakerAPI info, float width, float height) {
        float opad = 10f;

//        TooltipMakerAPI.PlanetInfoParams params = new TooltipMakerAPI.PlanetInfoParams();
//        params.showHazardRating = true;
//        params.showName = true;
//        info.showPlanetInfo(planet, width, width / 2, params, opad);

        info.showPlanetInfo(planet, width, width / 2, false, opad);

        if(isPlanetSurveyed()) {
            String desc = Util.isPlanetClaimedByNPC(planet)
                ? planet.getName() + " is the location of "
                : "While exploring " + planet.getName() + " your survey team discovered ";

            desc += getType().getPlaceDesc().toLowerCase() + ".";

            info.addPara(desc, 10, Misc.getTextColor(), Misc.getHighlightColor(), getType().getOutputName());

            showAbundanceInfoIfRelevant(info, ListInfoMode.INTEL);

            if(isCurrentlyAvailable()) {
                showExchangeInfo(info);
                showSkillInfoIfRelevant(info, ListInfoMode.INTEL);
            }

            if(getExcessStored() > 0) {
                info.addPara("%s " + getType().getOutputName() + " were left here after the last operation.",
                        10, Misc.getHighlightColor(), "" + getExcessStored());
            }
        } else {
            String worldDesc = planet.getTypeNameWithWorldLowerCase();

            String desc = "A veteran surveyor told you about " + Misc.getAOrAnFor(worldDesc) + " %s where their " +
                    "team found " + getType().getPlaceDesc().toLowerCase() + ".";

            info.addPara(desc, 10, Misc.getTextColor(), Misc.getHighlightColor(), worldDesc,
                    getType().getOutputName());

            info.showFullSurveyReqs(planet, true, 10);
        }

        addGenericButton(info, width, "Lay in course", BTN_ID_LAY_IN_COURSE).setShortcut(38, false);

        if(Global.getSettings().isDevMode()) {
            info.addButton("Go to planet", BTN_ID_GOTO, width, 20, 6);
        }
    }

    @Override
    public void buttonPressConfirmed(Object buttonId, IntelUIAPI ui) {
        switch ((String)buttonId) {
            case BTN_ID_GOTO: Util.teleportEntity(Global.getSector().getPlayerFleet(), planet); break;
            case BTN_ID_LAY_IN_COURSE: Global.getSector().layInCourseFor(planet); break;
        }

        ui.updateUIForItem(this);
    }

    @Override
    public Set<String> getIntelTags(SectorMapAPI map) {
        Set<String> tags = super.getIntelTags(map);
        SearchIntel search = SearchIntel.getInstance();

        if(!ModPlugin.SHOW_OPS_WHEN_REQUIRED_SKILL_IS_UNKNOWN && !isRequiredSkillKnown()) {
            tags.remove(Tags.INTEL_LOCAL);
        } else if(isImportant() || search == null) {
            tags.add(TAG);
        } else if((!search.isFilterUnavailableSet() || isCurrentlyAvailable())
                && search.isCommoditySelected(getType())
                && search.isOpSelected(getType())) {

            tags.add(TAG);
        }

        if(!isPlanetSurveyed()) {
            tags.add(Tags.INTEL_EXPLORATION);
        }

        return tags;
    }

    @Override
    public String getSortString() {
        String retVal = getSmallDescriptionTitle();
        SearchIntel search = SearchIntel.getInstance();

        if(search == null) return "";

        switch (search.getSortType()) {
            case DistFromFleet: {
                float ly = getLYFromPlayer();
                retVal = Util.alphabetizeNumber(ly > 0 ? ly : Misc.getDistance(planet, Global.getSector().getPlayerFleet()) / 2000000f);
            } break;
            case DistFromDest: {
                retVal = Util.alphabetizeNumber(getLYFromDestination());
            } break;
            case DistFromRoute: {
                retVal = Util.alphabetizeNumber(getLYFromRoute());
            } break;
            case BestValue: {
                float profit = isPlanetSurveyed() ? getProfitability(true) : 0;

                retVal = profit == Float.POSITIVE_INFINITY ? "  " : Util.alphabetizeNumber(100 - profit);
            } break;
        }

        return "ZZ" + retVal;
    }

    @Override
    public SectorEntityToken getMapLocation(SectorMapAPI map) {
        return planet;
    }

    @Override
    public String getIcon() {
        CommoditySpecAPI spec = getType().getOutput();

        return spec != null ? spec.getIconName() : null;
    }

    @Override
    public float getTimeRemainingFraction() {
        return abundanceCapacityFraction > 0
                ? getCurrentAbundanceBatches() / (getAbundanceCapacity() / (float)getType().getOutputCountPerBatch())
                : super.getTimeRemainingFraction();
    }

    public boolean isHidden() {
        return !ModPlugin.ENABLE_PLANET_OPS || super.isHidden();
    }
}
