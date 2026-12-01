package nomadic_survival.campaign.intel;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CoreUITabId;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.intel.BaseIntelPlugin;
import com.fs.starfarer.api.ui.*;
import com.fs.starfarer.api.util.Misc;
import nomadic_survival.ModPlugin;
import nomadic_survival.OperationType;
import nomadic_survival.Util;
import org.lazywizard.console.Console;
import org.lwjgl.input.Keyboard;

import java.awt.*;
import java.util.*;
import java.util.List;

public class SearchIntel extends BaseIntelPlugin {
    enum ButtonID { Apply, AutoApply, FilterUnavailable, FilterType }
    enum SortType { DistFromFleet, DistFromDest, DistFromRoute, BestValue }

    public static final float CHECK_BUTTON_HEIGHT = 25;

    public static SearchIntel getInstance() {
        return (SearchIntel) Global.getSector().getIntelManager().getFirstIntel(SearchIntel.class);
    }

    transient float width = 0;
    transient int checkButtonCount = 0;
    transient TooltipMakerAPI info;
    transient Map<CommoditySpecAPI, Set<OperationType>> knownOps = new HashMap<>();

    boolean filterUnavailable = true, filterByInput = false;
    SortType sortType = SortType.DistFromFleet;
    Set<String> selectedCommodities = new HashSet<>();
    Set<String> selectedOps = new HashSet<>();
    SectorEntityToken prevMoveTarget = null;

    public SortType getSortType() {
        return sortType;
    }
    public boolean isCommoditySelected(OperationType type) {
        if(selectedCommodities.isEmpty()) return true;

        if(isFilteredByInputInsteadOfOutput()) {
            for(String id : selectedCommodities) {
                if(type.isInputTaken(id)) return true;
            }

            return false;
        } else {
            return selectedCommodities.contains(type.getOutputID());

//            return type.getOutputID().equals(Commodities.PARTS)
//                    ? selectedCommodities.contains(Commodities.SHIP_WEAPONS)
//                    : selectedCommodities.contains(type.getOutputID());
        }
    }
    public boolean isOpSelected(OperationType opType) {
        return selectedOps.isEmpty() || selectedOps.contains(opType.getId());
    }
    public boolean isFilterUnavailableSet() {
        return filterUnavailable;
    }
    public boolean isFilteredByInputInsteadOfOutput() {
        return filterByInput;
    }
    public Map<CommoditySpecAPI, Set<OperationType>> getKnownOpsByOutput() {
        return knownOps;
    }
    public Map<CommoditySpecAPI, Set<OperationType>> getKnownOpsByInput() {
        Map<CommoditySpecAPI, Set<OperationType>> retVal = new HashMap<>();

        for (CommoditySpecAPI spec : Global.getSettings().getAllCommoditySpecs()) {
            if(knownOps.containsKey(spec)) {
                for (OperationType type : knownOps.get(spec)) {
                    for (OperationType.Input in : type.getInputs()) {
                        if(!retVal.containsKey(in.getCommodity())) {
                            retVal.put(in.getCommodity(), new HashSet<OperationType>());
                        }

                        retVal.get(in.getCommodity()).add(type);
                    }
                }
            }
        }

        return retVal;
    }

    private ButtonAPI addCheckButton(String text, Object key) {
        boolean selected = false;

        if(key instanceof SortType) {
            selected = sortType == key;
        } else if(key instanceof String) {
            selected = selectedCommodities.contains(key);
        } else if(key instanceof OperationType) {
            selected = selectedOps.contains(((OperationType) key).getId());
        }

        ButtonAPI box = info.addAreaCheckbox(text, key, Misc.getBasePlayerColor(), Misc.getDarkPlayerColor(),
                Misc.getBrightPlayerColor(), width * 0.5f -3, CHECK_BUTTON_HEIGHT, 3, true);

        box.setChecked(selected);

        if(++checkButtonCount % 2 == 0) {
            box.getPosition().setXAlignOffset(box.getPosition().getWidth() + 6);
            box.getPosition().setYAlignOffset(box.getPosition().getHeight());
            info.addSpacer(0f);
            info.getPrev().getPosition().setXAlignOffset(-(box.getPosition().getWidth() + 7));
        }

        return box;
    }

    public SearchIntel() {
        setNew(false);
    }

    public String getSmallDescriptionTitle() {
        return "Search Parameters";
    }
    public void createIntelInfo(TooltipMakerAPI info, ListInfoMode mode) {
        info.addPara(getSmallDescriptionTitle(), getTitleColor(mode), 0f);

        float pad = 3f;
        float opad = 10f;
        Color tc = Misc.getGrayColor();
        float initPad = (mode == ListInfoMode.IN_DESC) ? opad : pad;

        if(mode == ListInfoMode.MESSAGES) {
            info.addPara("Use the \"Planet Ops\" tag to search for planetary operations.", tc, initPad);
        } else {
            int icons = Global.getSector().getCampaignUI().getMaxIntelMapIcons();

            info.addPara("Filter which operations are shown", tc, initPad);

            if(icons < 1000) info.addPara("The map shows the top " + icons + " icons", tc, pad);
        }
    }
    public void createSmallDescription(TooltipMakerAPI info, float width, float height) {
        this.width = width;
        this.info = info;
        this.checkButtonCount = 0;

        int sitesLeftToDiscover = OperationIntel.getAllUnknown().size();

        if(sitesLeftToDiscover > 0) {
            info.beginGridFlipped(width, 1, 40, 10);
            info.addToGrid(0, 0, "Operation sites left to discover", "" + sitesLeftToDiscover);
            info.addGrid(10);
        } else {
            info.addPara("All operation sites have been discovered!", 10);
        }

        if (Global.getSettings().isDevMode()) {
            info.addAreaCheckbox("Only Show Available Operations", ButtonID.FilterUnavailable, Misc.getBasePlayerColor(),
                            Misc.getDarkPlayerColor(), Misc.getBrightPlayerColor(), width, CHECK_BUTTON_HEIGHT, 3, false)
                    .setChecked(filterUnavailable);
        }

        if (ModPlugin.SHOW_SORT_OPTIONS) {
//            TooltipMakerAPI.TooltipCreator bsTooltip = new TooltipMakerAPI.TooltipCreator() {
//                public boolean isTooltipExpandable(Object tooltipParam) {
//                    return false;
//                }
//                public float getTooltipWidth(Object tooltipParam) {
//                    return TOOLTIP_WIDTH;
//                }
//
//                public void createTooltip(TooltipMakerAPI tooltip, boolean expanded, Object tooltipParam) {
//                    tooltip.addPara("To update sorting by this method you must be in hyperspace and allow some time to pass unpaused.", 0f);
//                }
//            };

            info.addSectionHeading("Sort Order", Alignment.MID, 15);
            addCheckButton("Distance from Fleet", SortType.DistFromFleet);
            addCheckButton("Dist. from Destination", SortType.DistFromDest);
//            info.addTooltipToPrevious(bsTooltip, TooltipMakerAPI.TooltipLocation.LEFT);
            addCheckButton("Distance from Route", SortType.DistFromRoute);
//            info.addTooltipToPrevious(bsTooltip, TooltipMakerAPI.TooltipLocation.LEFT);
            addCheckButton("Profitability", SortType.BestValue);
        }

        info.addSectionHeading("Filtering by " + (filterByInput ? "Input" : "Output") + " Commodities", Alignment.MID, 15);
        info.addButton("Filter by " + (!filterByInput ? "Input" : "Output"), ButtonID.FilterType, width, CHECK_BUTTON_HEIGHT, 3);
        {
            Map<CommoditySpecAPI, Set<OperationType>> ops = filterByInput ? getKnownOpsByInput() : getKnownOpsByOutput();

            for (CommoditySpecAPI spec : Global.getSettings().getAllCommoditySpecs()) {
                // For sorting purposes, domain-grade parts and ship weapons are both considered "Ship Equipment"
                if (ops.containsKey(spec) && !spec.getId().equals(Commodities.PARTS)) {
                    addCheckButton(spec.getName(), spec.getId());
                }
            }

//            if (ops.size() % 2 == 1) checkButtonCount += 1;
        }

        if(ModPlugin.SHOW_OP_FILTERS) {
            boolean headingStillNeeded = true;
            Set<OperationType> opsAlreadyShown = new HashSet<>();
//            Set<String> commoditiesToUnselect = new HashSet<>();
            Map<CommoditySpecAPI, Set<OperationType>> ops = filterByInput
                    ? getKnownOpsByInput()
                    : getKnownOpsByOutput();
            boolean moreThanOneCommoditySelected = selectedCommodities.size() > 1;

            // Ship weapons and DGP count as the same commodity, so...
            if(selectedCommodities.size() == 2
                    && selectedCommodities.contains(Commodities.PARTS)
                    && selectedCommodities.contains(Commodities.SHIP_WEAPONS)) {

                moreThanOneCommoditySelected = false;
            }

            for (String id : selectedCommodities) {
                CommoditySpecAPI spec = Global.getSector().getEconomy().getCommoditySpec(id);

                if(!ops.containsKey(spec)) {
//                    commoditiesToUnselect.add(spec.getId());
                    // TODO Consider removing this stuff if no issues are found during playtesting
                    // commoditiesToUnselect stuff was only ever erroneously choosing DGPs to unselect
                    // I can't figure out why I was unselecting commodities in the first place, or how this block might be hit for a legitimate reason
                    // It was added in 1.3 with no patch notes that seem related to it. Suspected vestigial code...
                    // Keeping it commented out in case it turns out to still have a purpose
                    if(!spec.getId().equals(Commodities.PARTS)) {
                        String msg = "ERROR - Commodity is selected with no valid/known operations: " + spec;
                        Console.showMessage(msg);
                        ModPlugin.reportCrash(new RuntimeException(msg), true);
                    }

                    continue;
                }

                for (OperationType type : ops.get(spec)) {
                    if ((ops.get(spec).size() > 1 || moreThanOneCommoditySelected) && !opsAlreadyShown.contains(type)) {
                        if (headingStillNeeded) {
                            info.addSectionHeading("Filter by Operation Type", Alignment.MID, 15);
                            headingStillNeeded = false;

                            if (ops.size() % 2 == 1) checkButtonCount += 1;
                        }

                        addCheckButton(Util.getLengthLimitedString(type.getPlaceName(), 20), type);
                        opsAlreadyShown.add(type);
                    }
                }
            }

//            for (String id : commoditiesToUnselect) selectedCommodities.remove(id);
        }

        info.addSpacer(-(int)Math.floor(checkButtonCount * 0.5f + 0) * CHECK_BUTTON_HEIGHT);
    }
    public boolean hasImportantButton() {
        return false;
    }
    public void buttonPressConfirmed(Object buttonId, IntelUIAPI ui) {
        boolean ctrlHeld = Keyboard.isKeyDown(Keyboard.KEY_LCONTROL)
                || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL)
                || Keyboard.isKeyDown(Keyboard.KEY_LSHIFT)
                || Keyboard.isKeyDown(Keyboard.KEY_RSHIFT);

        if(buttonId instanceof ButtonID) {
            switch ((ButtonID)buttonId) {
                case Apply: {
                    Global.getSector().getCampaignUI().showCoreUITab(CoreUITabId.INTEL);
                } break;
                case FilterUnavailable: {
                    filterUnavailable = !filterUnavailable;
                } break;
                case FilterType: {
                    selectedCommodities.clear();
                    selectedOps.clear();
                    filterByInput = !filterByInput;
                } break;
            }
        } else if(buttonId instanceof SortType) {
            sortType = (SortType) buttonId;
        } else if(buttonId instanceof String) {
            if(ctrlHeld) {
                if (selectedCommodities.contains(buttonId)) selectedCommodities.remove(buttonId);
                else selectedCommodities.add((String) buttonId);
            } else {
                boolean unselect = selectedCommodities.contains(buttonId) && selectedCommodities.size() == 1;
                selectedCommodities.clear();
                if(!unselect) selectedCommodities.add((String) buttonId);
            }

            // For sorting purposes, domain-grade parts and ship weapons are both considered "Ship Equipment"
            if(selectedCommodities.contains(Commodities.SHIP_WEAPONS)) selectedCommodities.add(Commodities.PARTS);
            else selectedCommodities.remove(Commodities.PARTS);
        } else if(buttonId instanceof OperationType) {
            String opID = ((OperationType)buttonId).getId();

            if(ctrlHeld) {
                if (selectedOps.contains(opID)) selectedOps.remove(opID);
                else selectedOps.add(opID);
            } else {
                boolean unselect = selectedOps.contains(opID) && selectedOps.size() == 1;
                selectedOps.clear();
                if(!unselect) selectedOps.add(opID);
            }
        }

        // Unselect operations if their output/input commodity is unselected
        List<String> opsToUnselect = new LinkedList<>();
        for(String id : selectedOps) {
            OperationType op = OperationType.get(id);
            boolean shouldUnselect = true;

            if(filterByInput) {
                for(String commodityID : selectedCommodities) {
                    if(op.isInputTaken(commodityID)) {
                        shouldUnselect = false;
                        break;
                    }
                }
            } else {
                shouldUnselect = op.getOutputID().equals(Commodities.PARTS)
                        ? !selectedCommodities.contains(Commodities.SHIP_WEAPONS)
                        : !selectedCommodities.contains(op.getOutputID());
            }

            if(shouldUnselect) opsToUnselect.add(id);
        }
        for(String op : opsToUnselect) selectedOps.remove(op);

        // No operation button is shown for outputs with only one operation, so those are automatically selected
        if(!selectedOps.isEmpty()) {
            for (String outID : selectedCommodities) {
                if(outID.equals(Commodities.PARTS)) continue;

                CommoditySpecAPI out = Global.getSector().getEconomy().getCommoditySpec(outID);

                for (OperationType type : getKnownOpsByOutput().get(out)) {
                    if (getKnownOpsByOutput().get(out).size() == 1) selectedOps.add(type.getId());

                }
            }
        }

        ui.recreateIntelUI();
    }
    public Set<String> getIntelTags(SectorMapAPI map) {
        Set<String> tags = super.getIntelTags(map);
        tags.add(OperationIntel.TAG);
        return tags;
    }
    public String getSortString() {
        return " 0 ";
    }
    public String getIcon() {
        return Global.getSettings().getSpriteName("intel", "new_planet_info");
    }
    public void notifyPlayerAboutToOpenIntelScreen() {
        super.notifyPlayerAboutToOpenIntelScreen();

        knownOps.clear();

        for (IntelInfoPlugin intel : Global.getSector().getIntelManager().getIntel(OperationIntel.class)) {
            OperationIntel op = (OperationIntel)intel;
            CommoditySpecAPI out = op.getType().getOutput();

            // For sorting purposes, domain-grade parts and ship weapons are both considered "Ship Equipment"
            if(out.getId().equals(Commodities.PARTS)) {
                out = Global.getSector().getEconomy().getCommoditySpec(Commodities.SHIP_WEAPONS);
            }

            if(!knownOps.containsKey(out)) knownOps.put(out, new HashSet<OperationType>());

            knownOps.get(out).add(op.getType());
        }
    }
    protected void advanceImpl(float amount) {
//        SectorEntityToken target = Global.getSector().getUIData().getCourseTarget();
//
//        if(target != prevMoveTarget) {
//            Global.getSector().getCampaignUI().showCoreUITab(CoreUITabId.INTEL);
//
//            prevMoveTarget = target;
//        }
    }
    public boolean runWhilePaused() {
        return true;
    }

    Object readResolve() {
        info = null;
        knownOps = new HashMap<>();

        return this;
    }

    public boolean isHidden() {
        return !ModPlugin.ENABLE_PLANET_OPS || super.isHidden();
    }
}