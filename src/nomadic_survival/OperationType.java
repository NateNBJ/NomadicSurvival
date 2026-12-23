package nomadic_survival;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.MarketConditionAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import org.json.JSONException;
import org.json.JSONObject;
import org.lazywizard.console.Console;

import java.util.*;

public class OperationType {
    public enum HazardReductionType {
        NONE(0f, 1f, "ERROR"),
        MINING(0f, 75f, "mining strength"), // 2 Ventures with mining blasters and 4 Shepherds
        SALVAGE(0f, 0.4f, "salvage bonus"), // 1 salvage rig and 2 Shepherds
        SURVEY(0f, 50f, "survey cost reduction"), // 2 Ventures and 2 Shepherds
        ASSAULT(0f, 300f, "raid strength"), // 100 veteran marines and a Valkyrie
        SCANNING(300f, 700f, "sensor strength"); // 1 Apogee, 2 Ventures, 2 Hammerheads

        public static void printValues() {
            HazardReductionType[] types = HazardReductionType.values();

            for(HazardReductionType type : types) {
                Console.showMessage(type.toString() + " - " + type.getValueFor(Global.getSector().getPlayerFleet())
                        + " - " + (int)(100 * type.getScalarFor(Global.getSector().getPlayerFleet())) + "%");
            }
        }

        final String description;
        final float minVal, midVal;

        public String getDescription() {
            if(this == MINING && !ModPlugin.NEX_IS_ACTIVE) return SALVAGE.description;

            return description;
        }
        public float getMinVal() {
            return minVal;
        }
        public float getMidVal() {
            return midVal;
        }

        HazardReductionType(float minVal, float midVal, String desc) {
            this.minVal = minVal;
            this.midVal = midVal;
            this.description = desc;

            if(minVal >= midVal) throw new RuntimeException("minVal must be less than midVal");
        }

        public float getValueFor(CampaignFleetAPI fleet) {
            return switch(this) {
                case NONE -> 0f;
                case MINING -> Util.getMiningStrength(fleet);
                case SALVAGE -> Util.getSalvageBonus(fleet);
                case SURVEY -> Util.getSurveyBonus(fleet);
                case SCANNING -> Util.getSteadySensorStrength(fleet);
                case ASSAULT -> Util.getAssaultPower(fleet);
                default -> throw new RuntimeException("HazardReductionType not yet supported: " + this);
            };
        }
        public float getScalarFor(CampaignFleetAPI fleet) {
            if(this == NONE) return 1f;
            else if(this == MINING && !ModPlugin.NEX_IS_ACTIVE) return SALVAGE.getScalarFor(fleet);

            float val = getValueFor(fleet);

            if(val < minVal) val = minVal;

            val -= minVal;

            return 1f - val / (val + (midVal - minVal));
//            return (val - minVal) / (maxVal - minVal);
        }
    }
    public static class Input {
        String commodityID;
        int baseCount;
        float baseCountPerBatch;

        public boolean isValid() { return getCommodity() != null; }
        public boolean isPersonnel() {
            return getCommodity().isPersonnel();
        }
        public String getCommodityID() {
            return commodityID;
        }
        public int getBaseCount() {
            return baseCount;
        }
        public float getBaseCountPerBatch() {
            return baseCountPerBatch;
        }
        public CommoditySpecAPI getCommodity() {
            return Global.getSector().getEconomy().getCommoditySpec(commodityID);
        }

        public Input(String commodityID, int defaultCount) {
            this.commodityID = commodityID;
            this.baseCount = defaultCount;
        }
    }
    public static class Tags {
        public static final String
                RISKY = "RISKY",
                REFIT = "REFIT",
                RECYCLE = "RECYCLE";
    }
    public static final String OCCURRENCE_COUNT_ID_PREFIX = "sun_ns_op_count_";
    public static final String NO_CONDITION_REQUIRED = "sun_ns_no_condition_required";
    public static final Map<String, OperationType> INSTANCE_REGISTRY = new HashMap<>();
    public static final Map<String, List<OperationType>> REGISTRY_BY_CONDITION_GROUP = new HashMap<>();
    public static final Map<String, List<String>> RECYCLE_GROUPS = new HashMap<>();
    public static OperationType get(String id) {
        if(!INSTANCE_REGISTRY.containsKey(id)) throw new IllegalArgumentException("No OperationType exists with the id " + id);
        else return INSTANCE_REGISTRY.get(id);
    }
    public static Collection<OperationType> getAll() {
        return INSTANCE_REGISTRY.values();
    }
    public static List<OperationType> getAllForCondition(MarketConditionAPI mc, List<OperationType> listToModifyAndReturn) {
        String id = NO_CONDITION_REQUIRED;

        listToModifyAndReturn.clear();

        if(mc != null) {
            id = mc.getGenSpec() == null ? mc.getId() : Util.getConditionIdOrGroupId(mc.getGenSpec());
        }

        if(REGISTRY_BY_CONDITION_GROUP.containsKey(id)) {
            listToModifyAndReturn.addAll(REGISTRY_BY_CONDITION_GROUP.get(id));
        }

        // This is a workaround to allow for defining specific conditions as requirements, even if they're part of a group
        // Note that this will not apply when the condition id is the same as the condition group (e.g. hot and hot)
        if(mc != null && !id.equals(mc.getId()) && REGISTRY_BY_CONDITION_GROUP.containsKey(mc.getId())) {
            listToModifyAndReturn.addAll(REGISTRY_BY_CONDITION_GROUP.get(mc.getId()));
        }

        return listToModifyAndReturn;
    }

    private final Set<String> tags = new HashSet<>();
    private String id, name, requiredConditionGroup, outputID, rareOutputId, skillReqID, skillReqExcuse,
            shortName, placeDesc, introProse, placeName, batchName, batchDoName, despoilName, despoilDesc, batchesName,
            stillAvailableProse, blacklistedConditionID = null, skillBypassExplanation;
    private float occurrenceWeight, hazardScale, abundanceCostMult, skillReqChance,
            hazardReduction, despoilYieldMult, rareOutputChance, minHazardScalar;
    private int maxAbundance, minAbundance, maxAbundancePerMonth, minAbundancePerMonth, occurrenceLimit, firstVisitData,outputCount;
    private boolean abundanceRequired, despoilPreventsRegen, despoilRequiresSkill;
    private final List<Input> inputs = new ArrayList<>();
    private final Set<String>
            planetTypesWhereAvailable = new HashSet<>(),
            planetTypesBlacklist = new HashSet<>();
    private String[] skillBypassRes;
    private int[] skillBypassQuantities;
    private HazardReductionType hazardReductionType;

    public String getId() {
        return id;
    }
    public String getName() {
        return name;
    }
    public String getRequiredConditionGroup() {
        return requiredConditionGroup;
    }
    public String getOutputID() {
        return outputID;
    }
    public String getSkillReqID() {
        return skillReqID;
    }
    public String getSkillReqExcuse() {
        return skillReqExcuse;
    }
    public String getShortName() {
        return shortName;
    }
    public String getPlaceName() {
        return placeName;
    }
    public String getPlaceDesc() {
        return placeDesc;
    }
    public String getIntroProse() {
        return introProse;
    }
    public String getBatchName() {
        return batchName;
    }
    public String getBatchesName() {
        return batchesName;
    }
    public String getBatchDoName() {
        return batchDoName;
    }
    public String getBatchesToPerformName() {
        return batchesName + " to " + batchDoName;
    }
    public String getStillAvailableProse() {
        return stillAvailableProse;
    }
    public String getRareOutputId() { return rareOutputId; }
    public String getSkillBypassExplanation() {
        return skillBypassExplanation;
    }
    public String getOutputName() {
        String retVal = getOutput().getLowerCaseName().toLowerCase(); // getLowerCaseName doesn't always do its job the way I'd expect

        if(getOutputID().equals(Commodities.PARTS)) retVal = "Domain-grade parts"; // "Domain" is a proper noun

        return retVal;
    }
    public float getRareOutputChance() { return rareOutputChance; }
    public float getBaseOccurrenceWeight() {
        return occurrenceWeight;
    }
    public float getHazardScale() {
        return hazardScale;
    }
    public float getHazardReduction() {
        return hazardReduction;
    }
    public float getAbundanceCostMult() {
        return abundanceCostMult;
    }
    public int getMaxAbundancePerMonth() {
        return maxAbundancePerMonth;
    }
    public int getMinAbundancePerMonth() {
        return minAbundancePerMonth;
    }
    public float getSkillReqChance() {
        return skillReqChance;
    }
    public int getMaxAbundance() {
        return maxAbundance;
    }
    public int getMinAbundance() {
        return minAbundance;
    }
    public boolean isAbundanceRequired() {
        return abundanceRequired;
    }
    public boolean isSkillRequiredToDespoil() {
        return despoilRequiresSkill;
    }
    public String getDespoilName() {
        return despoilName;
    }
    public String getDespoilDesc() {
        return despoilDesc;
    }
    public float getDespoilYieldMult() {
        return despoilYieldMult;
    }
    public boolean isRegenPreventedByDespoiling() {
        return despoilPreventsRegen;
    }
    public int getOccurrenceLimit() {
        return occurrenceLimit;
    }
    public int getFirstVisitData() {
        return firstVisitData;
    }
    public int getOccurrenceCount() {
        String id = OCCURRENCE_COUNT_ID_PREFIX + getId();
        return (int)Global.getSector().getPersistentData().get(id);
    }
    public void incrementOccurrenceCount() {
        String id = OCCURRENCE_COUNT_ID_PREFIX + getId();
        int current = (int)Global.getSector().getPersistentData().get(id);
        Global.getSector().getPersistentData().put(id, current + 1);
    }
    public int getOutputCountPerBatch() {
        return ModPlugin.FUEL_PRICE_MULT != 1f && getOutput().isFuel()
                ? (int)(outputCount / ModPlugin.FUEL_PRICE_MULT)
                : outputCount;
    }
    public boolean isRisky() { return tags.contains(Tags.RISKY); }
    public boolean isRiskyForPersonnel() {
        return isRisky() && isAnyInputPersonnel();
    }
    public boolean isRareOutputSource() {
        return rareOutputId != null && !rareOutputId.isEmpty() && rareOutputChance > 0f;
    }
    public boolean isRareOutputSpecial() {
        return !Global.getSector().getEconomy().getAllCommodityIds().contains(rareOutputId);
    }
    public boolean isSkillBypassAvailable() {
        return skillBypassRes != null
                && skillBypassQuantities != null
                && skillBypassExplanation != null
                && !skillBypassExplanation.isEmpty();
    }
    public Set<String> getTags() {
        return tags;
    }
    public Set<String> getPlanetTypesWhereAvailable() {
        return planetTypesWhereAvailable;
    }
    public Set<String> getPlanetTypesBlacklist() {
        return planetTypesBlacklist;
    }
    public String[] getSkillBypassRes() {
        return skillBypassRes;
    }
    public int[] getSkillBypassQuantities() {
        return skillBypassQuantities;
    }
    public float getMinHazardScalar() {
        return minHazardScalar;
    }
    public HazardReductionType getHazardReductionType() {
        return hazardReductionType;
    }
    public boolean isRecycleOp() { return tags.contains(Tags.RECYCLE); }
    public boolean isRefitOp() { return tags.contains(Tags.REFIT); }
    public boolean isInputTaken(String commodityID) {
        for(Input in : inputs) {
            if(in.getCommodityID().equals(commodityID)) return true;
        }

        return false;
    }
    public boolean isAnyInputPersonnel() {
        for(Input in : inputs) {
            if(in.getCommodity().isPersonnel()) return true;
        }

        return false;
    }
    public boolean isCostVariableBasedOnFleetCapability() {
        return hazardReductionType != null && hazardReductionType != HazardReductionType.NONE && minHazardScalar < 1f;
    }
    public List<Input> getInputs() { return inputs; }
    public CommoditySpecAPI getOutput() {
        return Global.getSector().getEconomy().getCommoditySpec(outputID);
    }
    public String getRareOutputName() {
        return isRareOutputSpecial()
                ? Global.getSettings().getSpecialItemSpec(rareOutputId).getName()
                : Global.getSector().getEconomy().getCommoditySpec(rareOutputId).getLowerCaseName();
    }
    public int getOutputValuePerBatch() {
        return getOutput() == null ? 1 : getOutputCountPerBatch() * (int)getOutput().getBasePrice();
    }
    public boolean isAnySurvivalCommodityUsedAsInput() {
        Set<String> survivalCommodities = new HashSet<>(Arrays.asList("supplies", "fuel", "crew", "marines", "heavy_machinery"));

        for(Input in : inputs) {
            if(survivalCommodities.contains(in.getCommodityID())) return true;
        }

        return false;
    }
    public boolean isPossibleOnPlanet(PlanetAPI planet) {
        boolean isAvailableAtType = planetTypesWhereAvailable.isEmpty() || planetTypesWhereAvailable.contains(planet.getTypeId());
        boolean typeNotBlacklisted = planetTypesBlacklist.isEmpty() || !planetTypesBlacklist.contains(planet.getTypeId());
        boolean noBlacklistedConditions = true;

        if(blacklistedConditionID != null && planet.getMarket() != null) {
            for (MarketConditionAPI mc : planet.getMarket().getConditions()) {
                if(Util.isIdMatchedByConditionOrGroup(blacklistedConditionID, mc)) {
                    noBlacklistedConditions = false;
                    break;
                }
            }
        }

        return isAvailableAtType && typeNotBlacklisted && noBlacklistedConditions;
    }
    public boolean isAbundancePotentiallyRelevant() {
        return maxAbundance > 0;
    }
    public float getOccurrenceWeight(MarketConditionAPI mc) {
        float weight = getBaseOccurrenceWeight();
        String group = mc != null && mc.getGenSpec() != null ? mc.getGenSpec().getGroup() : null;

        if(group != null && group.equals(getRequiredConditionGroup())) {
            ConditionAdjustments mults = ConditionAdjustments.get(mc.getId());
            weight *= mults.getOccurrenceWeightMult();
        }

        return weight;
    }
    public float getHazardEffectScalar(CampaignFleetAPI fleet) {
        if(!isCostVariableBasedOnFleetCapability()) return 1f;

        float baseScalar = hazardReductionType.getScalarFor(fleet);

        return minHazardScalar + baseScalar * (1f - minHazardScalar);
    }

    public void setId(String id) {
        this.id = id;
    }
    public void setName(String name) {
        this.name = name;
    }
    public void setRequiredConditionGroup(String requiredConditionGroup) {
        this.requiredConditionGroup = requiredConditionGroup;
    }
    public void setSkillReqID(String skillReqID) {
        this.skillReqID = skillReqID;
    }
    public void setSkillReqExcuse(String skillReqExcuse) {
        this.skillReqExcuse = skillReqExcuse;
    }
    public void setShortName(String shortName) {
        this.shortName = shortName;
    }
    public void setPlaceDesc(String placeDesc) {
        this.placeDesc = placeDesc;
    }
    public void setIntroProse(String introProse) {
        this.introProse = introProse;
    }
    public void setPlaceName(String placeName) {
        this.placeName = placeName;
    }
    public void setBatchName(String batchName) {
        this.batchName = batchName;
    }
    public void setBatchDoName(String batchDoName) {
        this.batchDoName = batchDoName;
    }
    public void setDespoilName(String despoilName) {
        this.despoilName = despoilName;
    }
    public void setDespoilDesc(String despoilDesc) {
        this.despoilDesc = despoilDesc;
    }
    public void setBatchesName(String batchesName) {
        this.batchesName = batchesName;
    }
    public void setStillAvailableProse(String stillAvailableProse) {
        this.stillAvailableProse = stillAvailableProse;
    }
    public void setBlacklistedConditionID(String blacklistedConditionID) {
        this.blacklistedConditionID = blacklistedConditionID;
    }
    public void setOccurrenceWeight(float occurrenceWeight) {
        this.occurrenceWeight = occurrenceWeight;
    }
    public void setHazardScale(float hazardScale) {
        this.hazardScale = hazardScale;
    }
    public void setAbundanceCostMult(float abundanceCostMult) {
        this.abundanceCostMult = abundanceCostMult;
    }
    public void setSkillReqChance(float skillReqChance) {
        this.skillReqChance = skillReqChance;
    }
    public void setHazardReduction(float hazardReduction) {
        this.hazardReduction = hazardReduction;
    }
    public void setDespoilYieldMult(float despoilYieldMult) {
        this.despoilYieldMult = despoilYieldMult;
    }
    public void setMaxAbundance(int maxAbundance) {
        this.maxAbundance = maxAbundance;
    }
    public void setMinAbundance(int minAbundance) {
        this.minAbundance = minAbundance;
    }
    public void setMaxAbundancePerMonth(int maxAbundancePerMonth) {
        this.maxAbundancePerMonth = maxAbundancePerMonth;
    }
    public void setMinAbundancePerMonth(int minAbundancePerMonth) {
        this.minAbundancePerMonth = minAbundancePerMonth;
    }
    public void setOccurrenceLimit(int occurrenceLimit) {
        this.occurrenceLimit = occurrenceLimit;
    }
    public void setFirstVisitData(int firstVisitData) {
        this.firstVisitData = firstVisitData;
    }
    public void setAbundanceRequired(boolean abundanceRequired) {
        this.abundanceRequired = abundanceRequired;
    }
    public void setDespoilPreventsRegen(boolean despoilPreventsRegen) {
        this.despoilPreventsRegen = despoilPreventsRegen;
    }
    public void setDespoilRequiresSkill(boolean despoilRequiresSkill) {
        this.despoilRequiresSkill = despoilRequiresSkill;
    }
    public void setOutput(int count, String commodityID) {
        this.outputCount = count;
        this.outputID = commodityID;
    }
    public void setRareOutput(float percentChance, String itemID) {
        this.rareOutputChance = percentChance / 100f;
        this.rareOutputId = itemID;
    }
    public void setInput(int index, int baseCount, String commodityId) {
        if(index < 0 || index > 2) throw new IllegalArgumentException("The index must be at least 0 and at most 2");

        Input newInput = new Input(commodityId, baseCount);

        if(commodityId == null || commodityId.isEmpty()) {
            if(index < inputs.size()) {
                inputs.remove(index);
            }
        } else if(!newInput.isValid()) {
            throw new IllegalArgumentException(commodityId + " is not a known commodity ID");
        } else if(index < inputs.size()) {
            inputs.set(index, newInput);
        } else {
            inputs.add(index, newInput);
        }

        calculateBaseInputCountsPerBatch();
    }
    public void setMinHazardScalar(float minHazardScalar) {
        this.minHazardScalar = minHazardScalar;
    }
    public void setHazardReductionType(HazardReductionType hazardReductionType) {
        this.hazardReductionType = hazardReductionType;
    }
    private void calculateBaseInputCountsPerBatch() {
        if(isRiskyForPersonnel()) {
            float outputVal = getOutputValuePerBatch();
            float materialVal = 0;

            for(Input input : getInputs()) {
                input.baseCountPerBatch = input.baseCount;

                if(!input.isPersonnel()) materialVal += input.baseCountPerBatch * input.getCommodity().getBasePrice();
            }

            // Value of output should not be more than material input value to ensure non-negative casualty rates
            int iterations = 0;
            while(outputVal < materialVal) {
                if(++iterations > 100) throw new RuntimeException("Failed to sufficiently reduce material value of op inputs: "
                        + id + "(" + outputVal + " < " + materialVal + ")");

                for(Input input : getInputs()) {
                    if(!input.isPersonnel() && input.baseCountPerBatch > 0) {
                        input.baseCountPerBatch -= 1;
                        materialVal -= input.getCommodity().getBasePrice();

                        if(outputVal < materialVal) break;
                    }
                }
            }
        } else {
            float inputScale = 0;

            for(Input input : getInputs()) {
                float basePrice = input.isValid() ? input.getCommodity().getBasePrice() : 1;
                inputScale += input.getBaseCount() * basePrice;
            }

            inputScale = getOutputValuePerBatch() / inputScale;

            for(Input input : getInputs()) {
                input.baseCountPerBatch = input.baseCount * inputScale;
            }
        }
    }

    public OperationType(JSONObject data) throws JSONException {
        id = data.getString("id");

        if(id.isEmpty()) return;

        // Basic prose
        name = data.getString("name");
        shortName = data.getString("short_name");
        placeName = data.getString("place_name");
        placeDesc = data.getString("place_desc");
        introProse = data.getString("intro_prose");
        batchName = data.getString("batch_name");
        batchesName = data.getString("batches_name");
        batchDoName = data.getString("batch_do_name");
        stillAvailableProse = data.getString("still_available_prose");
        skillBypassExplanation = data.getString("skill_bypass_explanation");

        // Occurence and availability
        requiredConditionGroup = data.optString("required_condition_group", NO_CONDITION_REQUIRED);
        occurrenceWeight = (float) data.optDouble("occurrence_weight", -1);
        occurrenceLimit = data.optInt("occurrence_limit", Integer.MAX_VALUE);
        skillReqID = data.getString(ModPlugin.SIC_IS_ACTIVE ? "sc_aptitude_req_id" : "skill_req_id");
        skillReqExcuse = data.getString("skill_req_excuse");
        skillReqChance = (float) data.optDouble("skill_req_chance", 0);

        // Transaction data
        outputCount = data.optInt("output_count", 1);
        outputID = data.getString("output_id");
        rareOutputChance = (float) data.optDouble("rare_output_chance", 0.0);
        rareOutputId = data.getString("rare_output_id");
        hazardScale = (float) data.getDouble("hazard_scale");
        hazardReduction = (float) data.getDouble("hazard_reduction");
        minHazardScalar = (float) data.optDouble("min_hazard_scalar", 1.0);
        String str = data.optString("hazard_reduction_type", "NONE");
        hazardReductionType = str.isEmpty() ? HazardReductionType.NONE : HazardReductionType.valueOf(str); // Dunno why optString isn't working as I'd expect...

        // Abundance info
        abundanceCostMult = (float) data.optDouble("abundance_cost_mult", 1);
        minAbundancePerMonth = data.optInt("min_abundance_per_month", 0);
        maxAbundancePerMonth = data.optInt("max_abundance_per_month", 0);
        minAbundance = data.optInt("min_abundance", 0);
        maxAbundance = data.optInt("max_abundance", 0);
        abundanceRequired = data.getBoolean("abundance_required");
        firstVisitData = data.optInt("first_visit_data", 0);

        // Despoil info
        despoilName = data.getString("despoil_name");
        despoilDesc = data.getString("despoil_desc");
        despoilYieldMult = (float) data.optDouble("despoil_yield_mult", 0);
        despoilPreventsRegen = data.optBoolean("despoil_prevents_regen", false);
        despoilRequiresSkill = data.optBoolean("despoil_requires_skill", false);

        tags.clear();
        String allTags = data.getString("tags");
        if(!allTags.isEmpty()) {
            for(String tag : allTags.split(",")) {
                tags.add(tag.trim().toUpperCase());
            }
        }

        if(data.has("required_planet_type")) {
            String reqs = data.getString("required_planet_type");

            if (!reqs.isEmpty()) {
                for (String planetType : reqs.split(",")) {
                    if(planetType.trim().startsWith("!")) {
                        planetTypesBlacklist.add(planetType.trim().replace("!", ""));
                    } else {
                        planetTypesWhereAvailable.add(planetType.trim());
                    }
                }
            }
        }

        if(isRefitOp()) {
            // Then prevent the other conditionals from being selected
        } else if(isRecycleOp()) {
            String recycleGroupID = data.getString("input_0_id");

            for(String commodityID : RECYCLE_GROUPS.get(recycleGroupID)) {
                inputs.add(new Input(commodityID, 1));
            }
        } else {
            for (int i = 0; i < ModPlugin.MAX_INPUT_TYPES; ++i) {
                String pref = "input_" + i;

                if (data.has(pref + "_id")) {
                    String id = data.getString(pref + "_id");
                    int count = data.optInt(pref + "_count", 1);

                    if (!id.isEmpty()) inputs.add(new Input(id, count));
                }
            }

            calculateBaseInputCountsPerBatch();
        }

        String invalidCommodityIds = "";

        if(getOutput() == null) invalidCommodityIds += getOutputID();

        for(Input in : getInputs()) {
            if(!in.isValid()) {
                invalidCommodityIds += (invalidCommodityIds.isEmpty() ? "" : ", ") + in.getCommodityID();
            }
        }

        if (requiredConditionGroup.isEmpty()) {
            requiredConditionGroup = NO_CONDITION_REQUIRED;
        } else if (requiredConditionGroup.startsWith("!")) {
            blacklistedConditionID = requiredConditionGroup.replace("!", "");
            requiredConditionGroup = NO_CONDITION_REQUIRED;
        }

        if(!invalidCommodityIds.isEmpty()) {
            Global.getLogger(OperationType.class).warn("Operation type with ID " + id + " will be omitted because it " +
                    "references unknown commodity IDs: " + invalidCommodityIds);
        } else {
            if (!REGISTRY_BY_CONDITION_GROUP.containsKey(requiredConditionGroup)) {
                REGISTRY_BY_CONDITION_GROUP.put(requiredConditionGroup, new ArrayList<OperationType>());
            }

            REGISTRY_BY_CONDITION_GROUP.get(requiredConditionGroup).add(this);
            INSTANCE_REGISTRY.put(id, this);

            Global.getSector().getPersistentData().put(OCCURRENCE_COUNT_ID_PREFIX + getId(), 0);
        }

        String sbCost = data.getString("skill_bypass_cost");

        if(sbCost != null && !sbCost.isEmpty() && skillBypassExplanation != null && !skillBypassExplanation.isEmpty()) {
            String[] bypassCosts = sbCost.split(",");
            skillBypassRes = new String[bypassCosts.length];
            skillBypassQuantities = new int[bypassCosts.length];

            for(int i = 0; i < bypassCosts.length; ++i) {
                String[] split = bypassCosts[i].trim().split(" ");

                skillBypassRes[i] = split[1].trim();
                skillBypassQuantities[i] = Integer.parseInt(split[0].trim());
            }
        }
    }
}
