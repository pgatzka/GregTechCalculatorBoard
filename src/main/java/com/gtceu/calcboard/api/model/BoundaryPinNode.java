package com.gtceu.calcboard.api.model;

import com.gtceu.calcboard.api.model.role.BoundaryPinNodeRole;
import com.gtceu.calcboard.api.type.GTVoltageTier;

import java.util.List;
import java.util.Objects;

public abstract class BoundaryPinNode extends RecipeNode {

    public enum PinDirection {
        INPUT,
        OUTPUT
    }

    public static final String DEFAULT_INPUT_LABEL = "Input Pin";
    public static final String DEFAULT_OUTPUT_LABEL = "Output Pin";

    public BoundaryPinNode(String id, String name, PinDirection direction) {
        super(id, name, 20.0, 0.0, GTVoltageTier.LV);
        BoundaryPinNodeRole pinRole = new BoundaryPinNodeRole(direction, name != null ? name : "", 0, null);
        setRole(pinRole);
        this.setCardWidth(32);
        this.setCardHeight(32);
    }

    @Override
    public int getCardWidth() {
        return 32;
    }

    @Override
    public int getCardHeight() {
        return 32;
    }

    public PinDirection getDirection() {
        return asBoundaryPin().getDirection();
    }

    public void setDirection(PinDirection direction) {
        asBoundaryPin().setDirection(direction);
    }

    @Override
    public void setName(String name) {
        super.setName(name);
        if (isBoundaryPin() && !Objects.equals(asBoundaryPin().getPinLabel(), name)) {
            asBoundaryPin().setPinLabel(name != null ? name : "");
        }
    }

    public String getPinLabel() {
        return asBoundaryPin().getPinLabel();
    }

    public void setPinLabel(String pinLabel) {
        asBoundaryPin().setPinLabel(pinLabel);
    }

    public IngredientStack getBoundIngredient() {
        return asBoundaryPin().getBoundIngredient();
    }

    public void setBoundIngredient(IngredientStack boundIngredient) {
        asBoundaryPin().setBoundIngredient(boundIngredient);
    }

    public boolean isPassThrough() {
        return asBoundaryPin().isPassThrough();
    }

    public void setPassThrough(boolean passThrough) {
        asBoundaryPin().setPassThrough(passThrough);
    }

    /** The pin's single port stack: the output of an input pin, the input of an output pin. */
    public IngredientStack getPortStack() {
        List<IngredientStack> ports = getDirection() == PinDirection.INPUT ? getOutputs() : getInputs();
        return ports.isEmpty() ? null : ports.get(0);
    }

    public boolean isBound() {
        return getPortStack() != null;
    }

    /**
     * Binds the pin to a resource and gives it its port. The rate is the amount per second the pin
     * supplies or takes; a pin named after its default label is renamed after the resource.
     */
    public void bindIngredient(IngredientStack source, double ratePerSecond) {
        if (source == null) return;
        double rate = Math.max(0.0, ratePerSecond);
        IngredientStack portStack = source.isFluid()
                ? IngredientStack.fluid(source.getId(), source.getDisplayName(), rate, 1.0)
                : IngredientStack.item(source.getId(), source.getDisplayName(), rate, 1.0);
        List<IngredientStack> ports = getDirection() == PinDirection.INPUT ? getOutputs() : getInputs();
        ports.clear();
        ports.add(portStack);
        setBoundIngredient(portStack);
        if (DEFAULT_INPUT_LABEL.equals(getName()) || DEFAULT_OUTPUT_LABEL.equals(getName())) {
            setName(source.getDisplayName());
        }
    }

    /** Sets the amount per second the pin supplies or takes, keeping the bound resource. */
    public void setFlowRate(double ratePerSecond) {
        IngredientStack portStack = getPortStack();
        if (portStack == null) return;
        double rate = Math.max(0.0, ratePerSecond);
        if (Math.abs(portStack.getAmount() - rate) > 1e-9) {
            List<IngredientStack> ports = getDirection() == PinDirection.INPUT ? getOutputs() : getInputs();
            ports.set(0, portStack.withAmount(rate));
        }
        IngredientStack bound = getBoundIngredient();
        if (bound == null || Math.abs(bound.getAmount() - rate) > 1e-9) {
            setBoundIngredient((bound != null ? bound : portStack).withAmount(rate));
        }
    }

    public int getTargetPortIndex() {
        return asBoundaryPin().getTargetPortIndex();
    }

    public void setTargetPortIndex(int targetPortIndex) {
        asBoundaryPin().setTargetPortIndex(targetPortIndex);
    }

    @Override
    public boolean isBoundaryPin() {
        return true;
    }

    @Override
    public boolean isOperational(FlowGraph graph) {
        return true;
    }
}
